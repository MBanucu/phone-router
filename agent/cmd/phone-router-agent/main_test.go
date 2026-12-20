package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/coder/websocket"
)

const cliToken = "cli-secret-token"

func writeCLIFile(t *testing.T, dir, name, contents string) string {
	t.Helper()
	path := filepath.Join(dir, name)
	if err := os.WriteFile(path, []byte(contents), 0o600); err != nil {
		t.Fatalf("write %s: %v", name, err)
	}
	return path
}

func tokenEnv(name string) string {
	if name == config.TokenEnv {
		return cliToken
	}
	return ""
}

func TestRunPrintConfigRedactsToken(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "--print-config"}, tokenEnv, &stdout, &stderr)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stderr.Len() != 0 {
		t.Errorf("stderr = %q, want empty", stderr.String())
	}
	output := stdout.String()
	if strings.Contains(output, cliToken) {
		t.Fatalf("printed config leaked the token:\n%s", output)
	}
	if !strings.Contains(output, `"token": "[REDACTED]"`) {
		t.Errorf("printed config does not show a redacted token:\n%s", output)
	}
	if !strings.Contains(output, `"gadgetId": "laptop-1"`) {
		t.Errorf("printed config is missing gadgetId:\n%s", output)
	}
	if !strings.Contains(output, `"name": "herdr"`) {
		t.Errorf("printed config is missing services:\n%s", output)
	}
}

func TestRunRejectsTokenArgumentWithoutEchoingValue(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{}`)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "--print-config", "--token", cliToken}, tokenEnv, &stdout, &stderr)

	if code != 2 {
		t.Fatalf("run exit code = %d, want 2", code)
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("error output leaked the token argument:\n%s", stderr.String())
	}
	if !strings.Contains(stderr.String(), "flag provided but not defined") {
		t.Errorf("stderr = %q, want unknown flag error", stderr.String())
	}
}

func TestRunLiveModeFailsClosedOnMissingConfig(t *testing.T) {
	var stdout, stderr bytes.Buffer

	code := runContext(
		context.Background(),
		[]string{"--config", filepath.Join(t.TempDir(), "missing.json")},
		tokenEnv,
		&stdout,
		&stderr,
	)

	if code != 1 {
		t.Fatalf("run exit code = %d, want 1", code)
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if !strings.Contains(stderr.String(), "config") {
		t.Errorf("stderr = %q, want config error", stderr.String())
	}
}

func TestRunLiveModeAdmitsConfiguredService(t *testing.T) {
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		fmt.Fprint(writer, "ok")
	}))
	t.Cleanup(upstream.Close)
	port := upstream.Listener.Addr().(*net.TCPAddr).Port
	binDir := t.TempDir()
	cloudflared := writeCLIFile(t, binDir, "cloudflared", "#!/bin/sh\nprintf 'starting\\nhttps://cli-test.trycloudflare.com\\n'\nexec sleep 300\n")
	if err := os.Chmod(cloudflared, 0o755); err != nil {
		t.Fatalf("chmod fake cloudflared: %v", err)
	}
	t.Setenv("PATH", binDir+string(os.PathListSeparator)+os.Getenv("PATH"))

	registers := make(chan map[string]any, 1)
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		conn, err := websocket.Accept(writer, request, nil)
		if err != nil {
			return
		}
		defer conn.CloseNow()
		if request.URL.Path != "/_agent" {
			t.Errorf("request path = %q, want /_agent", request.URL.Path)
			return
		}
		if got := request.Header.Get("Authorization"); got != "Bearer "+cliToken {
			t.Errorf("Authorization = %q, want bearer token", got)
			return
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		messageType, payload, err := conn.Read(ctx)
		if err != nil || messageType != websocket.MessageText {
			t.Errorf("read manifest failed: type=%v err=%v", messageType, err)
			return
		}
		var manifest map[string]any
		if err := json.Unmarshal(payload, &manifest); err != nil {
			t.Errorf("manifest parse failed: %v", err)
			return
		}
		if manifest["type"] != "manifest" || manifest["service"] != "herdr" {
			t.Errorf("manifest = %v, want manifest for herdr", manifest)
			return
		}
		reply := `{"admitted":true,"lease":{"leaseId":"cli-lease","generation":1,"rotateBy":1700000900000}}`
		if err := conn.Write(ctx, websocket.MessageText, []byte(reply)); err != nil {
			t.Errorf("write admission failed: %v", err)
			return
		}
		messageType, payload, err = conn.Read(ctx)
		if err == nil && messageType == websocket.MessageText {
			var register map[string]any
			if json.Unmarshal(payload, &register) == nil {
				registers <- register
			}
		}
		for {
			if _, _, err := conn.Read(ctx); err != nil {
				return
			}
		}
	}))
	t.Cleanup(server.Close)

	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "laptop-1",
  "services": [{"name": "herdr", "localPort": %d, "provider": "cloudflare-quick"}]
}`, server.URL, port))
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(ctx, []string{"--config", configPath}, tokenEnv, stdout, stderr)
	}()
	waitForOutput(t, stdout, "admitted service=herdr generation=1")
	waitForOutput(t, stdout, "registered service=herdr endpoint=https://cli-test.trycloudflare.com")
	select {
	case register := <-registers:
		if register["type"] != "register" || register["endpoint"] != "https://cli-test.trycloudflare.com" {
			t.Fatalf("register frame = %v, want endpoint https://cli-test.trycloudflare.com", register)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("directory did not receive register frame")
	}
	cancel()
	select {
	case code := <-result:
		if code != 0 {
			t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
	case <-time.After(2 * time.Second):
		t.Fatal("run did not stop after cancellation")
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatal("run output leaked the token")
	}
}

type safeBuffer struct {
	mu     sync.Mutex
	buffer bytes.Buffer
}

func (b *safeBuffer) Write(p []byte) (int, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.buffer.Write(p)
}

func (b *safeBuffer) String() string {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.buffer.String()
}

func waitForOutput(t *testing.T, buffer *safeBuffer, expected string) {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for {
		if strings.Contains(buffer.String(), expected) {
			return
		}
		if time.Now().After(deadline) {
			t.Fatalf("output %q did not contain %q", buffer.String(), expected)
		}
		time.Sleep(5 * time.Millisecond)
	}
}

func TestRunDaemonModeAppliesFlipAndLogsAck(t *testing.T) {
	ackSeen := make(chan map[string]any, 1)
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.URL.Path != "/_events" {
			http.NotFound(writer, request)
			return
		}
		if got := request.Header.Get("Authorization"); got != "Bearer "+cliToken {
			http.Error(writer, "unauthorized", http.StatusUnauthorized)
			return
		}
		conn, err := websocket.Accept(writer, request, nil)
		if err != nil {
			return
		}
		defer conn.CloseNow()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if _, _, err := conn.Read(ctx); err != nil {
			return
		}
		writeText := func(value any) bool {
			payload, err := json.Marshal(value)
			if err != nil {
				return false
			}
			return conn.Write(ctx, websocket.MessageText, payload) == nil
		}
		if !writeText(map[string]any{"type": "subscribed", "services": []string{"herdr"}}) {
			return
		}
		if !writeText(map[string]any{
			"type": "snapshot",
			"services": []map[string]any{{
				"service": "herdr", "generation": 1,
				"endpoint": "https://one.example.test", "provider": "cloudflare-quick",
				"issuedAt": int64(1700000000000), "expiresAt": int64(1700000600000),
				"health": "healthy", "candidates": []any{},
			}},
		}) {
			return
		}
		if !writeText(map[string]any{
			"type": "endpoint.changed", "service": "herdr", "generation": 2,
			"endpoint": "https://two.example.test", "provider": "cloudflare-quick",
			"issuedAt": int64(1700000001000), "expiresAt": int64(1700000601000),
			"health": "healthy", "candidates": []any{},
			"seq": 3, "reason": "rotation", "handoverId": "handover-cli",
			"ackRequired": true, "ackDeadline": int64(1700000090000),
		}) {
			return
		}
		_, payload, err := conn.Read(ctx)
		if err != nil {
			return
		}
		var ack map[string]any
		if json.Unmarshal(payload, &ack) == nil {
			ackSeen <- ack
		}
	}))
	t.Cleanup(server.Close)

	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "`+server.URL+`",
  "gadgetId": "laptop-1",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	cachePath := filepath.Join(dir, "cache.json")
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(
			ctx, []string{"--config", configPath, "daemon", "--cache", cachePath}, tokenEnv, stdout, stderr)
	}()
	waitForOutput(t, stdout, "ack service=herdr handoverId=handover-cli")
	select {
	case ack := <-ackSeen:
		if ack["type"] != "endpoint.ack" || ack["handoverId"] != "handover-cli" {
			t.Fatalf("ack frame = %v", ack)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("server never received endpoint.ack")
	}
	cancel()
	select {
	case code := <-result:
		if code != 0 {
			t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
	case <-time.After(2 * time.Second):
		t.Fatal("daemon did not stop after cancellation")
	}
	data, err := os.ReadFile(cachePath)
	if err != nil {
		t.Fatalf("read cache: %v", err)
	}
	if !strings.Contains(string(data), "https://two.example.test") {
		t.Fatalf("cache was not updated:\n%s", data)
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) ||
		strings.Contains(string(data), cliToken) {
		t.Fatal("daemon output or cache leaked the token")
	}
}

func TestRunLiveModeStopsOnPolicyClose(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		conn, err := websocket.Accept(writer, request, nil)
		if err != nil {
			return
		}
		defer conn.CloseNow()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if _, _, err := conn.Read(ctx); err != nil {
			return
		}
		_ = conn.Close(websocket.StatusPolicyViolation, "unknown gadget")
	}))
	t.Cleanup(server.Close)

	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "`+server.URL+`",
  "gadgetId": "laptop-1",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	var stdout, stderr bytes.Buffer
	code := runContext(context.Background(), []string{"--config", configPath}, tokenEnv, &stdout, &stderr)

	if code != 1 {
		t.Fatalf("run exit code = %d, want 1; stderr: %s", code, stderr.String())
	}
	if !strings.Contains(stderr.String(), "1008") {
		t.Errorf("stderr = %q, want policy close 1008", stderr.String())
	}
	if strings.Contains(stderr.String(), cliToken) {
		t.Fatal("error output leaked the token")
	}
}

func TestRunReportsInvalidTokenWithoutLeakingIt(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	secret := "invalid secret token"
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "--print-config"}, func(name string) string {
		if name == config.TokenEnv {
			return secret
		}
		return ""
	}, &stdout, &stderr)

	if code != 1 {
		t.Fatalf("run exit code = %d, want 1", code)
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if strings.Contains(stderr.String(), secret) {
		t.Fatalf("error output leaked the token:\n%s", stderr.String())
	}
	if !strings.Contains(stderr.String(), "token") {
		t.Errorf("stderr = %q, want token validation error", stderr.String())
	}
}

const resolveConfigTemplate = `{
  "directoryUrl": %q,
  "gadgetId": "laptop-1",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`

func writeResolveConfig(t *testing.T, dir, directoryURL string) string {
	t.Helper()
	return writeCLIFile(t, dir, "agent.json", fmt.Sprintf(resolveConfigTemplate, directoryURL))
}

type seenRequest struct {
	method string
	path   string
	auth   string
}

func lookupResponse(now time.Time, candidates []string) string {
	expiresAt := now.Add(10*time.Minute + 30*time.Second).UnixMilli()
	return fmt.Sprintf(
		`{"service":"herdr","provider":"cloudflare-quick","endpoint":"https://tunnel.example.test",`+
			`"generation":7,"issuedAt":%d,"expiresAt":%d,"health":"healthy","candidates":[%s]}`,
		now.UnixMilli(), expiresAt, strings.Join(candidates, ","))
}

func candidateJSON(kind, address string, expiresAt int64) string {
	return fmt.Sprintf(
		`{"kind":%q,"address":%q,"ttl":300000,"expiresAt":%d}`, kind, address, expiresAt)
}

func sshLookupDocument(now time.Time, service, endpoint string, generation int64, expiresAt int64, candidates ...string) string {
	return fmt.Sprintf(
		`{"service":%q,"provider":"pinggy","endpoint":%q,"generation":%d,`+
			`"issuedAt":%d,"expiresAt":%d,"health":"healthy","candidates":[%s]}`,
		service, endpoint, generation, now.UnixMilli(), expiresAt, strings.Join(candidates, ","))
}

func startCountingListener(t *testing.T) (string, *atomic.Int64) {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen counting server: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	var accepted atomic.Int64
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			accepted.Add(1)
			go func() {
				defer connection.Close()
				io.Copy(connection, connection)
			}()
		}
	}()
	return listener.Addr().String(), &accepted
}

func TestRunResolvePrintsLookupCandidatesInOrderWithCountdown(t *testing.T) {
	now := time.Now()
	candidateExpires := now.Add(5*time.Minute + 30*time.Second).UnixMilli()
	seen := make(chan seenRequest, 1)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen <- seenRequest{method: r.Method, path: r.URL.Path, auth: r.Header.Get("Authorization")}
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("lan", "http://192.168.1.20:7681", candidateExpires),
			candidateJSON("tunnel", "https://tunnel.example.test", now.Add(10*time.Minute+30*time.Second).UnixMilli()),
		}))
	}))
	defer server.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, server.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr"}, tokenEnv, &stdout, &stderr)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stderr.Len() != 0 {
		t.Errorf("stderr = %q, want empty", stderr.String())
	}
	request := <-seen
	if request.method != http.MethodGet || request.path != "/_resolve/herdr" {
		t.Errorf("request = %+v, want GET /_resolve/herdr", request)
	}
	if request.auth != "Bearer "+cliToken {
		t.Errorf("Authorization header = %q, want bearer token", request.auth)
	}
	output := stdout.String()
	if strings.Contains(output, cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("resolve output leaked the token:\n%s", output)
	}
	for _, expected := range []string{
		"service: herdr",
		"endpoint: https://tunnel.example.test",
		"generation: 7",
		"expires in: 10m",
		"1. lan http://192.168.1.20:7681 (expires in 5m",
		"2. tunnel https://tunnel.example.test (expires in 10m",
	} {
		if !strings.Contains(output, expected) {
			t.Errorf("output missing %q:\n%s", expected, output)
		}
	}
	first := strings.Index(output, "1. lan ")
	second := strings.Index(output, "2. tunnel ")
	if first < 0 || second < 0 || first >= second {
		t.Errorf("candidates are not printed in returned rank order:\n%s", output)
	}
}

func TestRunResolveJSONPrintsLookupDocument(t *testing.T) {
	now := time.Now()
	seen := make(chan seenRequest, 1)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen <- seenRequest{method: r.Method, path: r.URL.Path, auth: r.Header.Get("Authorization")}
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("tunnel", "https://tunnel.example.test", now.Add(10*time.Minute+30*time.Second).UnixMilli()),
			candidateJSON("lan", "http://192.168.1.20:7681", now.Add(5*time.Minute).UnixMilli()),
		}))
	}))
	defer server.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, server.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr", "--json"}, tokenEnv, &stdout, &stderr)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stderr.Len() != 0 {
		t.Errorf("stderr = %q, want empty", stderr.String())
	}
	if request := <-seen; request.path != "/_resolve/herdr" {
		t.Errorf("request path = %q, want /_resolve/herdr", request.path)
	}
	var printed struct {
		Service    string `json:"service"`
		Endpoint   string `json:"endpoint"`
		Generation int64  `json:"generation"`
		Candidates []struct {
			Kind    string `json:"kind"`
			Address string `json:"address"`
		} `json:"candidates"`
	}
	if err := json.Unmarshal(stdout.Bytes(), &printed); err != nil {
		t.Fatalf("resolve --json output is not valid JSON: %v\n%s", err, stdout.String())
	}
	if printed.Service != "herdr" || printed.Endpoint != "https://tunnel.example.test" || printed.Generation != 7 {
		t.Errorf("printed lookup = %+v", printed)
	}
	if len(printed.Candidates) != 2 || printed.Candidates[0].Kind != "tunnel" || printed.Candidates[1].Kind != "lan" {
		t.Errorf("candidates = %+v, want returned rank order preserved", printed.Candidates)
	}
	if strings.Contains(stdout.String(), cliToken) {
		t.Fatalf("resolve --json leaked the token:\n%s", stdout.String())
	}
}

func TestRunResolveExitsNotFoundOn404WithoutLeakingToken(t *testing.T) {
	seen := make(chan seenRequest, 1)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen <- seenRequest{method: r.Method, path: r.URL.Path, auth: r.Header.Get("Authorization")}
		http.Error(w, "missing "+cliToken, http.StatusNotFound)
	}))
	defer server.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, server.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr"}, tokenEnv, &stdout, &stderr)

	if code != 3 {
		t.Fatalf("run exit code = %d, want 3; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if request := <-seen; request.auth != "Bearer "+cliToken {
		t.Errorf("Authorization header = %q, want bearer token", request.auth)
	}
	if !strings.Contains(stderr.String(), "not found") {
		t.Errorf("stderr = %q, want not found message", stderr.String())
	}
	if strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("not-found error leaked the token:\n%s", stderr.String())
	}
}

func TestRunResolveExitsAuthOnRejectedToken(t *testing.T) {
	for _, status := range []int{http.StatusUnauthorized, http.StatusForbidden} {
		t.Run(fmt.Sprintf("HTTP %d", status), func(t *testing.T) {
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				http.Error(w, "rejected "+cliToken, status)
			}))
			defer server.Close()
			dir := t.TempDir()
			configPath := writeResolveConfig(t, dir, server.URL)
			var stdout, stderr bytes.Buffer

			code := run([]string{"--config", configPath, "resolve", "herdr"}, tokenEnv, &stdout, &stderr)

			if code != 5 {
				t.Fatalf("run exit code = %d, want 5; stderr: %s", code, stderr.String())
			}
			if stdout.Len() != 0 {
				t.Errorf("stdout = %q, want empty", stdout.String())
			}
			if !strings.Contains(stderr.String(), "authentication") {
				t.Errorf("stderr = %q, want authentication message", stderr.String())
			}
			if strings.Contains(stderr.String(), cliToken) {
				t.Fatalf("auth error leaked the token:\n%s", stderr.String())
			}
		})
	}
}

func TestRunResolveExitsUnreachableWhenDirectoryTimesOut(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		<-r.Context().Done()
	}))
	defer server.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, server.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr"}, tokenEnv, &stdout, &stderr)

	if code != 4 {
		t.Fatalf("run exit code = %d, want 4; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if !strings.Contains(stderr.String(), "unreachable") {
		t.Errorf("stderr = %q, want unreachable message", stderr.String())
	}
	if strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("timeout error leaked the token:\n%s", stderr.String())
	}
}

func TestRunResolveExitsUnreachableWhenDirectoryRefusesConnection(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	address := server.URL
	server.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, address)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr"}, tokenEnv, &stdout, &stderr)

	if code != 4 {
		t.Fatalf("run exit code = %d, want 4; stderr: %s", code, stderr.String())
	}
	if !strings.Contains(stderr.String(), "unreachable") {
		t.Errorf("stderr = %q, want unreachable message", stderr.String())
	}
}

func TestRunResolveRejectsMalformedResponseWithoutLeakingBody(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, `{"service":"herdr","endpoint":%q}`, cliToken)
	}))
	defer server.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, server.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr"}, tokenEnv, &stdout, &stderr)

	if code != 1 {
		t.Fatalf("run exit code = %d, want 1; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("malformed response error leaked response body:\n%s", stderr.String())
	}
}

func TestRunResolveRejectsInvalidServiceBeforeRequest(t *testing.T) {
	requests := make(chan struct{}, 1)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests <- struct{}{}
	}))
	defer server.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, server.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "../admin"}, tokenEnv, &stdout, &stderr)

	if code != 2 {
		t.Fatalf("run exit code = %d, want 2; stderr: %s", code, stderr.String())
	}
	select {
	case <-requests:
		t.Fatal("invalid service name triggered a directory request")
	default:
	}
	if !strings.Contains(stderr.String(), "service") {
		t.Errorf("stderr = %q, want service validation message", stderr.String())
	}
}

func deadProbeAddress(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen for dead probe address: %v", err)
	}
	address := listener.Addr().String()
	if err := listener.Close(); err != nil {
		t.Fatalf("close dead probe listener: %v", err)
	}
	return address
}

func liveProbeAddress(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen for live probe address: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	return listener.Addr().String()
}

func TestRunResolveProbePrefersLiveHotspotOverTunnel(t *testing.T) {
	now := time.Now()
	hotspot := liveProbeAddress(t)
	var tunnelHits atomic.Int64
	tunnel := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tunnelHits.Add(1)
		w.WriteHeader(http.StatusOK)
	}))
	defer tunnel.Close()
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("hotspot", hotspot, now.Add(5*time.Minute).UnixMilli()),
			candidateJSON("tunnel", tunnel.URL, now.Add(10*time.Minute).UnixMilli()),
		}))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr", "--probe"}, tokenEnv, &stdout, &stderr)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stderr.Len() != 0 {
		t.Errorf("stderr = %q, want empty", stderr.String())
	}
	output := stdout.String()
	if !strings.Contains(output, "chosen: hotspot "+hotspot) {
		t.Errorf("output missing chosen hotspot:\n%s", output)
	}
	if !strings.Contains(output, "1. ok hotspot "+hotspot) {
		t.Errorf("output missing ok hotspot probe result:\n%s", output)
	}
	if tunnelHits.Load() != 0 {
		t.Errorf("tunnel probe hits = %d, want 0 after best local candidate succeeded", tunnelHits.Load())
	}
	if strings.Contains(output, cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("probe output leaked the token:\n%s", output)
	}
}

func TestRunResolveProbeFallsBackToTunnelWhenHotspotIsDown(t *testing.T) {
	now := time.Now()
	hotspot := deadProbeAddress(t)
	var tunnelMethod atomic.Value
	var tunnelAuth atomic.Value
	tunnel := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tunnelMethod.Store(r.Method)
		tunnelAuth.Store(r.Header.Get("Authorization"))
		w.WriteHeader(http.StatusOK)
	}))
	defer tunnel.Close()
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("hotspot", hotspot, now.Add(5*time.Minute).UnixMilli()),
			candidateJSON("tunnel", tunnel.URL, now.Add(10*time.Minute).UnixMilli()),
		}))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr", "--probe"}, tokenEnv, &stdout, &stderr)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stderr.Len() != 0 {
		t.Errorf("stderr = %q, want empty", stderr.String())
	}
	output := stdout.String()
	if !strings.Contains(output, "chosen: tunnel "+tunnel.URL) {
		t.Errorf("output missing chosen tunnel:\n%s", output)
	}
	if !strings.Contains(output, "1. failed hotspot "+hotspot) {
		t.Errorf("output missing failed hotspot probe:\n%s", output)
	}
	if !strings.Contains(output, "2. ok tunnel "+tunnel.URL) {
		t.Errorf("output missing ok tunnel probe:\n%s", output)
	}
	if method, _ := tunnelMethod.Load().(string); method != http.MethodHead {
		t.Errorf("tunnel probe method = %q, want HEAD", method)
	}
	if auth, _ := tunnelAuth.Load().(string); auth != "" {
		t.Errorf("tunnel probe Authorization = %q, want empty (never send directory bearer to candidates)", auth)
	}
	if strings.Contains(output, cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("probe output leaked the token:\n%s", output)
	}
}

func TestRunResolveProbeJSONIncludesChosenAndProbeResults(t *testing.T) {
	now := time.Now()
	hotspot := deadProbeAddress(t)
	tunnel := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))
	defer tunnel.Close()
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("hotspot", hotspot, now.Add(5*time.Minute).UnixMilli()),
			candidateJSON("tunnel", tunnel.URL, now.Add(10*time.Minute).UnixMilli()),
		}))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr", "--probe", "--json"}, tokenEnv, &stdout, &stderr)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	var printed struct {
		Service    string `json:"service"`
		Generation int64  `json:"generation"`
		Chosen     *struct {
			Kind    string `json:"kind"`
			Address string `json:"address"`
		} `json:"chosen"`
		Probes []struct {
			Kind    string `json:"kind"`
			Address string `json:"address"`
			Outcome string `json:"outcome"`
		} `json:"probes"`
	}
	if err := json.Unmarshal(stdout.Bytes(), &printed); err != nil {
		t.Fatalf("resolve --probe --json output is not valid JSON: %v\n%s", err, stdout.String())
	}
	if printed.Service != "herdr" || printed.Generation != 7 {
		t.Errorf("printed lookup = %+v", printed)
	}
	if printed.Chosen == nil || printed.Chosen.Kind != "tunnel" || printed.Chosen.Address != tunnel.URL {
		t.Errorf("printed chosen = %+v, want tunnel %s", printed.Chosen, tunnel.URL)
	}
	if len(printed.Probes) != 2 {
		t.Fatalf("printed probes = %+v, want 2", printed.Probes)
	}
	if printed.Probes[0].Kind != "hotspot" || printed.Probes[0].Outcome != "failed" {
		t.Errorf("first probe = %+v, want failed hotspot", printed.Probes[0])
	}
	if printed.Probes[1].Kind != "tunnel" || printed.Probes[1].Outcome != "ok" {
		t.Errorf("second probe = %+v, want ok tunnel", printed.Probes[1])
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("probe JSON leaked the token:\n%s", stdout.String())
	}
}

func TestRunResolveProbeExitsUnreachableWhenNoCandidateIsReachable(t *testing.T) {
	now := time.Now()
	hotspot := deadProbeAddress(t)
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("hotspot", hotspot, now.Add(5*time.Minute).UnixMilli()),
		}))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr", "--probe"}, tokenEnv, &stdout, &stderr)

	if code != 4 {
		t.Fatalf("run exit code = %d, want 4; stderr: %s", code, stderr.String())
	}
	output := stdout.String()
	if !strings.Contains(output, "chosen: none") {
		t.Errorf("output missing chosen none:\n%s", output)
	}
	if !strings.Contains(output, "1. failed hotspot "+hotspot) {
		t.Errorf("output missing failed hotspot probe:\n%s", output)
	}
	if !strings.Contains(stderr.String(), "no candidate reachable") {
		t.Errorf("stderr = %q, want no candidate reachable message", stderr.String())
	}
	if strings.Contains(output, cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("probe output leaked the token:\n%s", output)
	}
}

func startEchoListener(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen echo server: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer connection.Close()
				_, _ = io.Copy(connection, connection)
			}()
		}
	}()
	return listener.Addr().String()
}

func TestRunSSHProxyPipesStdinThroughChosenTCPCandidate(t *testing.T) {
	now := time.Now()
	deadHotspot := deadProbeAddress(t)
	echoAddress := startEchoListener(t)
	var tunnelHits atomic.Int64
	tunnel := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tunnelHits.Add(1)
		w.WriteHeader(http.StatusOK)
	}))
	defer tunnel.Close()
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("hotspot", deadHotspot, now.Add(5*time.Minute).UnixMilli()),
			candidateJSON("hotspot", echoAddress, now.Add(5*time.Minute).UnixMilli()),
			candidateJSON("tunnel", tunnel.URL, now.Add(10*time.Minute).UnixMilli()),
		}))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := runContextWithInput(
		context.Background(),
		[]string{"--config", configPath, "ssh-proxy", "herdr"},
		tokenEnv,
		strings.NewReader("ping through proxy\n"),
		&stdout,
		&stderr,
	)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stdout.String() != "ping through proxy\n" {
		t.Fatalf("stdout = %q, want echoed stdin", stdout.String())
	}
	if !strings.Contains(stderr.String(), "chosen hotspot "+echoAddress) {
		t.Errorf("stderr missing chosen hotspot:\n%s", stderr.String())
	}
	if tunnelHits.Load() != 0 {
		t.Errorf("tunnel probe hits = %d, want 0 (TCP candidates only)", tunnelHits.Load())
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("ssh-proxy output leaked the token")
	}
}

func TestRunSSHProxyFailsClosedWhenOnlyTunnelCandidateExists(t *testing.T) {
	now := time.Now()
	var tunnelHits atomic.Int64
	tunnel := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tunnelHits.Add(1)
		w.WriteHeader(http.StatusOK)
	}))
	defer tunnel.Close()
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("tunnel", tunnel.URL, now.Add(10*time.Minute).UnixMilli()),
		}))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := runContextWithInput(
		context.Background(),
		[]string{"--config", configPath, "ssh-proxy", "herdr"},
		tokenEnv,
		strings.NewReader("never sent\n"),
		&stdout,
		&stderr,
	)

	if code != 4 {
		t.Fatalf("run exit code = %d, want 4; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if tunnelHits.Load() != 0 {
		t.Errorf("tunnel probe hits = %d, want 0", tunnelHits.Load())
	}
	if !strings.Contains(stderr.String(), "no") || !strings.Contains(stderr.String(), "candidate") {
		t.Errorf("stderr = %q, want no candidate error", stderr.String())
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("ssh-proxy output leaked the token")
	}
}

func TestRunSSHProxyFailsClosedWhenTCPCandidatesAreDown(t *testing.T) {
	now := time.Now()
	deadHotspot := deadProbeAddress(t)
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, lookupResponse(now, []string{
			candidateJSON("hotspot", deadHotspot, now.Add(5*time.Minute).UnixMilli()),
		}))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := runContextWithInput(
		context.Background(),
		[]string{"--config", configPath, "ssh-proxy", "herdr"},
		tokenEnv,
		strings.NewReader("never sent\n"),
		&stdout,
		&stderr,
	)

	if code != 4 {
		t.Fatalf("run exit code = %d, want 4; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if !strings.Contains(stderr.String(), "candidate") {
		t.Errorf("stderr = %q, want candidate reachability error", stderr.String())
	}
}

func TestRunSSHProxyResolvesFullDirectoryNameEndpointAndDoesNotLeakToken(t *testing.T) {
	now := time.Now()
	echoAddress, _ := startCountingListener(t)
	seen := make(chan seenRequest, 2)
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen <- seenRequest{method: r.Method, path: r.URL.Path, auth: r.Header.Get("Authorization")}
		fmt.Fprint(w, sshLookupDocument(
			now,
			"ssh.dir",
			"tcp://"+echoAddress,
			7,
			now.Add(10*time.Minute).UnixMilli(),
			candidateJSON("tunnel", "https://tunnel.example.test", now.Add(10*time.Minute).UnixMilli()),
		))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := runContextWithInput(
		context.Background(),
		[]string{"--config", configPath, "ssh-proxy", "ssh.dir"},
		tokenEnv,
		strings.NewReader("echo through ssh.dir\n"),
		&stdout,
		&stderr,
	)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stdout.String() != "echo through ssh.dir\n" {
		t.Fatalf("stdout = %q, want echoed stdin through endpoint", stdout.String())
	}
	if !strings.Contains(stderr.String(), "ssh-proxy: service=ssh.dir chosen endpoint "+echoAddress) {
		t.Errorf("stderr missing chosen endpoint:\n%s", stderr.String())
	}
	request := <-seen
	if request.method != http.MethodGet || request.path != "/_resolve/ssh.dir" {
		t.Errorf("directory request = %+v, want GET /_resolve/ssh.dir", request)
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("ssh-proxy output leaked the token")
	}
}


func TestRunSSHProxyRepeatsLookupAfterFailedProbe(t *testing.T) {
	now := time.Now()
	dead := deadProbeAddress(t)
	echoAddress, _ := startCountingListener(t)
	var directoryCalls atomic.Int64
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		call := directoryCalls.Add(1)
		endpoint := dead
		if call > 1 {
			endpoint = echoAddress
		}
		fmt.Fprint(w, sshLookupDocument(
			now,
			"ssh.dir",
			"tcp://"+endpoint,
			7,
			now.Add(10*time.Minute).UnixMilli(),
		))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := runContextWithInput(
		context.Background(),
		[]string{"--config", configPath, "ssh-proxy", "ssh.dir"},
		tokenEnv,
		strings.NewReader("retried echo\n"),
		&stdout,
		&stderr,
	)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stdout.String() != "retried echo\n" {
		t.Fatalf("stdout = %q, want echoed stdin after retry", stdout.String())
	}
	if directoryCalls.Load() != 2 {
		t.Fatalf("directory calls = %d, want 2", directoryCalls.Load())
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("ssh-proxy output leaked the token")
	}
}

func TestRunSSHProxyFailsClosedOnExpiredLookupWithoutDialing(t *testing.T) {
	now := time.Now()
	address, accepted := startCountingListener(t)
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, sshLookupDocument(
			now,
			"ssh.dir",
			"tcp://"+address,
			7,
			now.Add(-time.Millisecond).UnixMilli(),
		))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := runContextWithInput(
		context.Background(),
		[]string{"--config", configPath, "ssh-proxy", "ssh.dir"},
		tokenEnv,
		strings.NewReader("never sent\n"),
		&stdout,
		&stderr,
	)

	if code != 3 {
		t.Fatalf("run exit code = %d, want 3 for expired lookup; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if accepted.Load() != 0 {
		t.Errorf("server accepted %d connections, want 0 before expiry check", accepted.Load())
	}
	if !strings.Contains(stderr.String(), "expired") {
		t.Errorf("stderr = %q, want expired lookup error", stderr.String())
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("ssh-proxy output leaked the token")
	}
}

func TestRunSSHProxyRejectsNonSSHBannerWithoutForwardingClientBytes(t *testing.T) {
	now := time.Now()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen non-SSH server: %v", err)
	}
	defer listener.Close()
	var received atomic.Int64
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer connection.Close()
				_, _ = connection.Write([]byte("HTTP/1.1 200 OK\r\n\r\n"))
				buffer := make([]byte, 256)
				for {
					read, err := connection.Read(buffer)
					received.Add(int64(read))
					if err != nil {
						return
					}
				}
			}()
		}
	}()
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, sshLookupDocument(
			now,
			"ssh.dir",
			"tcp://"+listener.Addr().String(),
			7,
			now.Add(10*time.Minute).UnixMilli(),
		))
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := runContextWithInput(
		context.Background(),
		[]string{"--config", configPath, "ssh-proxy", "ssh.dir"},
		tokenEnv,
		strings.NewReader("never sent\n"),
		&stdout,
		&stderr,
	)

	if code != 4 {
		t.Fatalf("run exit code = %d, want 4; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if received.Load() != 0 {
		t.Errorf("non-SSH server received %d client bytes, want 0", received.Load())
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("ssh-proxy output leaked the token")
	}
}

func TestRunResolveRejectsUnknownOptionBeforeRequest(t *testing.T) {
	requests := make(chan struct{}, 1)
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests <- struct{}{}
	}))
	defer directory.Close()
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "resolve", "herdr", "--probe", "--bogus"}, tokenEnv, &stdout, &stderr)

	if code != 2 {
		t.Fatalf("run exit code = %d, want 2; stderr: %s", code, stderr.String())
	}
	select {
	case <-requests:
		t.Fatal("unknown resolve option triggered a directory request")
	default:
	}
	if !strings.Contains(stderr.String(), "--probe") {
		t.Errorf("usage does not mention --probe:\n%s", stderr.String())
	}
}

func waitForListeningAddress(t *testing.T, buffer *safeBuffer) string {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	prefix := "local-proxy: listening on "
	for {
		output := buffer.String()
		if index := strings.Index(output, prefix); index >= 0 {
			rest := output[index+len(prefix):]
			if newline := strings.IndexByte(rest, '\n'); newline >= 0 {
				return strings.TrimSpace(rest[:newline])
			}
		}
		if time.Now().After(deadline) {
			t.Fatalf("output %q did not contain local-proxy listening address", output)
		}
		time.Sleep(5 * time.Millisecond)
	}
}

func TestRunLocalProxyRoutesHostToEndpointLease(t *testing.T) {
	var upstreamHost string
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		upstreamHost = request.Host
		fmt.Fprint(writer, "local-proxy-origin")
	}))
	t.Cleanup(upstream.Close)
	seen := make(chan seenRequest, 1)
	directory := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		seen <- seenRequest{method: request.Method, path: request.URL.Path, auth: request.Header.Get("Authorization")}
		now := time.Now()
		fmt.Fprintf(writer, `{"service":"herdr.dir","provider":"cloudflare-quick","endpoint":%q,`+
			`"generation":7,"issuedAt":%d,"expiresAt":%d,"health":"healthy","candidates":[]}`,
			upstream.URL, now.UnixMilli(), now.Add(10*time.Minute).UnixMilli())
	}))
	t.Cleanup(directory.Close)
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, directory.URL)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(
			ctx,
			[]string{"--config", configPath, "local-proxy", "--listen", "127.0.0.1:0", "--suffix", ".dir"},
			tokenEnv,
			stdout,
			stderr)
	}()
	proxyAddress := waitForListeningAddress(t, stdout)
	client := &http.Client{
		Timeout: 5 * time.Second,
		Transport: &http.Transport{
			Proxy:             nil,
			DisableKeepAlives: true,
			DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
				return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, network, proxyAddress)
			},
		},
	}
	response, err := client.Get("http://herdr.dir/from-cli")
	if err != nil {
		t.Fatalf("request through local-proxy: %v; stderr: %s", err, stderr.String())
	}
	body, err := io.ReadAll(response.Body)
	response.Body.Close()
	if err != nil {
		t.Fatalf("read local-proxy response: %v", err)
	}
	if string(body) != "local-proxy-origin" {
		t.Fatalf("body = %q, want local-proxy-origin", body)
	}
	if upstreamHost != "herdr.dir" {
		t.Errorf("upstream Host = %q, want herdr.dir", upstreamHost)
	}
	select {
	case request := <-seen:
		if request.method != http.MethodGet || request.path != "/_resolve/herdr.dir" {
			t.Errorf("directory request = %+v, want GET /_resolve/herdr.dir", request)
		}
		if request.auth != "Bearer "+cliToken {
			t.Errorf("directory Authorization = %q, want bearer token", request.auth)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("directory did not receive resolve request")
	}
	cancel()
	select {
	case code := <-result:
		if code != 0 {
			t.Fatalf("local-proxy exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
	case <-time.After(2 * time.Second):
		t.Fatal("local-proxy did not stop after cancellation")
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatal("local-proxy output leaked the token")
	}
}

func TestRunLocalProxyRequiresLoopbackListenAddress(t *testing.T) {
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, "https://router.example.test")
	var stdout, stderr bytes.Buffer
	code := runContext(
		context.Background(),
		[]string{"--config", configPath, "local-proxy", "--listen", "0.0.0.0:8080"},
		tokenEnv,
		&stdout,
		&stderr)
	if code != 1 {
		t.Fatalf("run exit code = %d, want 1; stderr: %s", code, stderr.String())
	}
	if !strings.Contains(stderr.String(), "loopback") {
		t.Errorf("stderr = %q, want loopback error", stderr.String())
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatal("local-proxy output leaked the token")
	}
}

func freeResolverUDPAddress(t *testing.T) string {
	t.Helper()
	conn, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("reserve free UDP address: %v", err)
	}
	address := conn.LocalAddr().String()
	if err := conn.Close(); err != nil {
		t.Fatalf("close reserved UDP socket: %v", err)
	}
	return address
}

func resolverQueryPacket(id uint16, name string) []byte {
	packet := make([]byte, 12)
	binary.BigEndian.PutUint16(packet[0:2], id)
	binary.BigEndian.PutUint16(packet[2:4], 0x0100)
	binary.BigEndian.PutUint16(packet[4:6], 1)
	for _, label := range strings.Split(name, ".") {
		packet = append(packet, byte(len(label)))
		packet = append(packet, label...)
	}
	packet = append(packet, 0)
	question := make([]byte, 4)
	binary.BigEndian.PutUint16(question[0:2], 1)
	binary.BigEndian.PutUint16(question[2:4], 1)
	return append(packet, question...)
}

func exchangeResolverQuery(t *testing.T, address string, packet []byte) []byte {
	t.Helper()
	conn, err := net.DialTimeout("udp", address, time.Second)
	if err != nil {
		t.Fatalf("dial resolver: %v", err)
	}
	defer conn.Close()
	if err := conn.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
		t.Fatalf("set resolver deadline: %v", err)
	}
	if _, err := conn.Write(packet); err != nil {
		t.Fatalf("write resolver query: %v", err)
	}
	buffer := make([]byte, 512)
	n, err := conn.Read(buffer)
	if err != nil {
		t.Fatalf("read resolver response: %v", err)
	}
	return append([]byte(nil), buffer[:n]...)
}

func TestRunResolverModeAnswersDirectoryNameThroughDirectoryLookup(t *testing.T) {
	now := time.Now()
	endpoint := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer endpoint.Close()
	seen := make(chan seenRequest, 1)
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen <- seenRequest{method: r.Method, path: r.URL.Path, auth: r.Header.Get("Authorization")}
		fmt.Fprint(w, lookupResponseWithEndpoint(now, "herdr.dir", endpoint.URL))
	}))
	defer directory.Close()
	listen := freeResolverUDPAddress(t)
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "resolver.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "resolver-c",
  "resolver": {
    "listen": %q,
    "suffix": "dir",
    "upstream": "127.0.0.1:9"
  }
}`, directory.URL, listen))
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(ctx, []string{"--config", configPath, "resolver"}, tokenEnv, stdout, stderr)
	}()
	waitForOutput(t, stdout, "resolver listening")

	response := exchangeResolverQuery(t, listen, resolverQueryPacket(0x4242, "herdr.dir"))
	if len(response) < 12 {
		t.Fatalf("resolver response length = %d, want at least 12", len(response))
	}
	if binary.BigEndian.Uint16(response[0:2]) != 0x4242 {
		t.Fatalf("resolver response id = %#x, want 0x4242", binary.BigEndian.Uint16(response[0:2]))
	}
	if binary.BigEndian.Uint16(response[6:8]) != 1 {
		t.Fatalf("resolver answer count = %d, want 1; response: %x", binary.BigEndian.Uint16(response[6:8]), response)
	}
	if !bytes.Contains(response, []byte{127, 0, 0, 1}) {
		t.Fatalf("resolver response does not answer 127.0.0.1: %x", response)
	}
	request := <-seen
	if request.method != http.MethodGet || request.path != "/_resolve/herdr.dir" {
		t.Errorf("directory request = %+v, want GET /_resolve/herdr.dir", request)
	}
	if request.auth != "Bearer "+cliToken {
		t.Errorf("directory Authorization = %q, want bearer token", request.auth)
	}

	cancel()
	select {
	case code := <-result:
		if code != 0 {
			t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
	case <-time.After(2 * time.Second):
		t.Fatal("resolver did not stop after cancellation")
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatal("resolver output leaked the token")
	}
}

func lookupResponseWithEndpoint(now time.Time, service, endpoint string) string {
	expiresAt := now.Add(10*time.Minute + 30*time.Second).UnixMilli()
	return fmt.Sprintf(
		`{"service":%q,"provider":"cloudflare-quick","endpoint":%q,`+
			`"generation":7,"issuedAt":%d,"expiresAt":%d,"health":"healthy","candidates":[]}`,
		service, endpoint, now.UnixMilli(), expiresAt)
}

func TestRunResolverModeProbesLeaseAndRepeatsLookupAfterFailure(t *testing.T) {
	now := time.Now()
	dead := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "dead lease", http.StatusServiceUnavailable)
	}))
	defer dead.Close()
	var liveProbeHits atomic.Int64
	live := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodHead {
			liveProbeHits.Add(1)
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer live.Close()
	var directoryCalls atomic.Int64
	directory := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		call := directoryCalls.Add(1)
		if call == 1 {
			fmt.Fprint(w, lookupResponseWithEndpoint(now, "herdr.dir", dead.URL))
			return
		}
		fmt.Fprint(w, lookupResponseWithEndpoint(now, "herdr.dir", live.URL))
	}))
	defer directory.Close()
	listen := freeResolverUDPAddress(t)
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "resolver.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "resolver-c",
  "resolver": {
    "listen": %q,
    "suffix": "dir",
    "upstream": "127.0.0.1:9"
  }
}`, directory.URL, listen))
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(ctx, []string{"--config", configPath, "resolver"}, tokenEnv, stdout, stderr)
	}()
	waitForOutput(t, stdout, "resolver listening")

	response := exchangeResolverQuery(t, listen, resolverQueryPacket(0x4343, "herdr.dir"))
	if len(response) < 12 || binary.BigEndian.Uint16(response[6:8]) != 1 {
		t.Fatalf("resolver response = %x, want one answer after repeated lease probe", response)
	}
	if !bytes.Contains(response, []byte{127, 0, 0, 1}) {
		t.Fatalf("resolver response does not answer 127.0.0.1: %x", response)
	}
	if directoryCalls.Load() != 2 {
		t.Fatalf("directory calls = %d, want 2 after failed lease probe", directoryCalls.Load())
	}
	if liveProbeHits.Load() != 1 {
		t.Fatalf("live endpoint probe hits = %d, want 1", liveProbeHits.Load())
	}

	cancel()
	select {
	case code := <-result:
		if code != 0 {
			t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
	case <-time.After(2 * time.Second):
		t.Fatal("resolver did not stop after cancellation")
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatal("resolver output leaked the token")
	}
}

func TestRunResolverModeFailsClosedWithoutResolverConfig(t *testing.T) {
	dir := t.TempDir()
	configPath := writeResolveConfig(t, dir, "https://router.example.test")
	var stdout, stderr bytes.Buffer

	code := runContext(context.Background(), []string{"--config", configPath, "resolver"}, tokenEnv, &stdout, &stderr)

	if code != 1 {
		t.Fatalf("run exit code = %d, want 1; stderr: %s", code, stderr.String())
	}
	if !strings.Contains(stderr.String(), "resolver") {
		t.Errorf("stderr = %q, want missing resolver config error", stderr.String())
	}
	if strings.Contains(stderr.String(), cliToken) {
		t.Fatal("resolver error leaked the token")
	}
}

func TestRunPublisherRegistrarInterceptsDNSAndPublishesToDirectory(t *testing.T) {
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		fmt.Fprint(writer, "ok")
	}))
	t.Cleanup(upstream.Close)
	upstreamPort := upstream.Listener.Addr().(*net.TCPAddr).Port
	binDir := t.TempDir()
	cloudflared := writeCLIFile(t, binDir, "cloudflared", "#!/bin/sh\nprintf 'starting\\nhttps://registrar-test.trycloudflare.com\\n'\nexec sleep 300\n")
	if err := os.Chmod(cloudflared, 0o755); err != nil {
		t.Fatalf("chmod fake cloudflared: %v", err)
	}
	t.Setenv("PATH", binDir+string(os.PathListSeparator)+os.Getenv("PATH"))

	const apiKey = "registrar-api-secret"
	registers := make(chan map[string]any, 4)
	publishes := make(chan map[string]any, 4)
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.URL.Path == "/_publish" {
			if got := request.Header.Get("Authorization"); got != "Bearer "+cliToken {
				t.Errorf("publish Authorization = %q, want directory gadget bearer", got)
				http.Error(writer, "unauthorized", http.StatusUnauthorized)
				return
			}
			var fields map[string]any
			if err := json.NewDecoder(request.Body).Decode(&fields); err != nil {
				t.Errorf("decode publish request: %v", err)
				http.Error(writer, "bad", http.StatusBadRequest)
				return
			}
			publishes <- fields
			response := map[string]any{
				"name":       fields["name"],
				"origin":     fields["origin"],
				"generation": fields["generation"],
				"expiresAt":  int64(1900000000000),
			}
			writer.Header().Set("Content-Type", "application/json")
			if err := json.NewEncoder(writer).Encode(response); err != nil {
				t.Errorf("encode publish response: %v", err)
			}
			return
		}
		if request.URL.Path != "/_agent" {
			http.NotFound(writer, request)
			return
		}
		if got := request.Header.Get("Authorization"); got != "Bearer "+cliToken {
			http.Error(writer, "unauthorized", http.StatusUnauthorized)
			return
		}
		conn, err := websocket.Accept(writer, request, nil)
		if err != nil {
			return
		}
		defer conn.CloseNow()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		messageType, payload, err := conn.Read(ctx)
		if err != nil || messageType != websocket.MessageText {
			return
		}
		var manifest map[string]any
		if json.Unmarshal(payload, &manifest) != nil {
			return
		}
		writeJSONFrame(t, conn, ctx, map[string]any{
			"admitted": true,
			"lease": map[string]any{
				"leaseId": "registrar-lease", "generation": 1,
				"rotateBy": time.Now().Add(10 * time.Minute).UnixMilli(),
			},
		})
		if _, payload, err := conn.Read(ctx); err == nil {
			var register map[string]any
			if json.Unmarshal(payload, &register) == nil && register["type"] == "register" {
				registers <- register
			}
		}
		for {
			if _, _, err := conn.Read(ctx); err != nil {
				return
			}
		}
	}))
	t.Cleanup(server.Close)

	dnsPort := reserveLoopbackPort(t)
	apiPort := reserveLoopbackPort(t)
	apiAddr := fmt.Sprintf("127.0.0.1:%d", apiPort)
	dnsAddr := fmt.Sprintf("127.0.0.1:%d", dnsPort)
	dir := t.TempDir()
	writeCLIFile(t, dir, "registrar.key", apiKey+"\n")
	configPath := writeCLIFile(t, dir, "agent.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "laptop-1",
  "registrar": {
    "hostname": "domain-register.dir",
    "dnsListen": %q,
    "apiListen": %q,
    "apiKeyFile": "registrar.key"
  },
  "services": [{"name": "herdr", "localPort": %d, "provider": "cloudflare-quick"}]
}`, server.URL, dnsAddr, apiAddr, upstreamPort))
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(ctx, []string{"--config", configPath}, tokenEnv, stdout, stderr)
	}()
	waitForOutput(t, stdout, "registrar listening")
	waitForOutput(t, stdout, "registered service=herdr endpoint=https://registrar-test.trycloudflare.com")
	select {
	case <-registers:
	case <-time.After(2 * time.Second):
		t.Fatal("directory did not receive agent register frame")
	}

	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
			var dialer net.Dialer
			return dialer.DialContext(ctx, network, apiAddr)
		},
	}
	client := &http.Client{Timeout: 2 * time.Second, Transport: transport}
	registerRequest, err := http.NewRequest(
		"POST",
		fmt.Sprintf("http://domain-register.dir:%d/api/register", apiPort),
		strings.NewReader(fmt.Sprintf(`{"name":"site.dir","origin":"127.0.0.1:%d"}`, upstreamPort)),
	)
	if err != nil {
		t.Fatalf("new registrar request: %v", err)
	}
	registerRequest.Header.Set("Authorization", "Bearer "+apiKey)
	registerRequest.Header.Set("Content-Type", "application/json")
	response, err := client.Do(registerRequest)
	if err != nil {
		t.Fatalf("registrar register request: %v", err)
	}
	response.Body.Close()
	if response.StatusCode != http.StatusCreated {
		t.Fatalf("registrar register status = %d, want 201", response.StatusCode)
	}
	select {
	case publish := <-publishes:
		if publish["action"] != "register" || publish["name"] != "site.dir" ||
			publish["origin"] != fmt.Sprintf("127.0.0.1:%d", upstreamPort) ||
			publish["generation"] != float64(1) || publish["ttlSeconds"] != float64(31536000) {
			t.Fatalf("publish request = %v", publish)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("directory did not receive publish declaration")
	}

	dnsResponse := exchangeUDPFromTest(t, dnsAddr, dnsQueryForTest(0x4242, "domain-register.dir"))
	if len(dnsResponse) < 4 || dnsResponse[3]&0x0f != 0 ||
		!bytes.Contains(dnsResponse, []byte{127, 0, 0, 1}) {
		t.Fatalf("DNS interception response = %x", dnsResponse)
	}

	cancel()
	select {
	case code := <-result:
		if code != 0 {
			t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
	case <-time.After(3 * time.Second):
		t.Fatal("run did not stop after cancellation")
	}
	combined := stdout.String() + stderr.String()
	if strings.Contains(combined, cliToken) || strings.Contains(combined, apiKey) {
		t.Fatal("agent output leaked a bearer or registrar API key")
	}
}

func writeJSONFrame(t *testing.T, conn *websocket.Conn, ctx context.Context, value any) {
	t.Helper()
	payload, err := json.Marshal(value)
	if err != nil {
		t.Errorf("encode websocket frame: %v", err)
		return
	}
	if err := conn.Write(ctx, websocket.MessageText, payload); err != nil {
		t.Errorf("write websocket frame: %v", err)
	}
}

func reserveLoopbackPort(t *testing.T) int {
	t.Helper()
	for attempt := 0; attempt < 100; attempt++ {
		listener, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatalf("reserve tcp port: %v", err)
		}
		port := listener.Addr().(*net.TCPAddr).Port
		listener.Close()
		packet, err := net.ListenPacket("udp", fmt.Sprintf("127.0.0.1:%d", port))
		if err != nil {
			continue
		}
		packet.Close()
		tcpAgain, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port))
		if err != nil {
			continue
		}
		tcpAgain.Close()
		return port
	}
	t.Fatal("cannot reserve loopback port")
	return 0
}

func dnsQueryForTest(id uint16, name string) []byte {
	var out []byte
	out = append(out, byte(id>>8), byte(id))
	out = append(out, 0x01, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0)
	for _, label := range strings.Split(name, ".") {
		out = append(out, byte(len(label)))
		out = append(out, label...)
	}
	out = append(out, 0, 0, 1, 0, 1)
	return out
}

func exchangeUDPFromTest(t *testing.T, address string, query []byte) []byte {
	t.Helper()
	conn, err := net.DialTimeout("udp", address, time.Second)
	if err != nil {
		t.Fatalf("dial udp dns: %v", err)
	}
	defer conn.Close()
	if err := conn.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
		t.Fatalf("set udp deadline: %v", err)
	}
	if _, err := conn.Write(query); err != nil {
		t.Fatalf("write dns query: %v", err)
	}
	buffer := make([]byte, 1024)
	n, err := conn.Read(buffer)
	if err != nil {
		t.Fatalf("read dns response: %v", err)
	}
	return append([]byte(nil), buffer[:n]...)
}
