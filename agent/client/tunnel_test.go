package client_test

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/tunnel"
	"github.com/coder/websocket"
)

func writeTunnelScript(t *testing.T, body string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "fake-tunnel")
	if err := os.WriteFile(path, []byte("#!/bin/sh\n"+body), 0o755); err != nil {
		t.Fatalf("write fake tunnel script: %v", err)
	}
	return path
}

func startUpstream(t *testing.T) int {
	t.Helper()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, "ok")
	}))
	t.Cleanup(server.Close)
	return server.Listener.Addr().(*net.TCPAddr).Port
}

func closedLocalPort(t *testing.T) int {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	port := listener.Addr().(*net.TCPAddr).Port
	if err := listener.Close(); err != nil {
		t.Fatalf("close listener: %v", err)
	}
	return port
}

func tunnelConfig(directoryURL string, localPort int) config.Config {
	return config.Config{
		DirectoryURL: directoryURL,
		GadgetID:     "laptop-1",
		Token:        testToken,
		Services: []config.Service{
			{Name: testService, LocalPort: localPort, Provider: testProvider},
		},
	}
}

func tunnelOptions(script string) tunnel.Options {
	return tunnel.Options{
		Command: func(config.Service, string) ([]string, error) {
			return []string{script}, nil
		},
		StartupTimeout:    2 * time.Second,
		ProbeTimeout:      150 * time.Millisecond,
		ProbeAttempts:     1,
		ProbeRetryDelay:   10 * time.Millisecond,
		RestartInitial:    40 * time.Millisecond,
		RestartMax:        80 * time.Millisecond,
		RestartMultiplier: 2,
		RestartJitter:     0,
	}
}

func readPIDFile(t *testing.T, path string) int {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for {
		data, err := os.ReadFile(path)
		if err == nil {
			pid, parseErr := strconv.Atoi(strings.TrimSpace(string(data)))
			if parseErr == nil && pid > 0 {
				return pid
			}
		}
		if time.Now().After(deadline) {
			t.Fatalf("pid file %s was not written", path)
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func pidAlive(pid int) bool {
	if pid <= 0 {
		return false
	}
	data, err := os.ReadFile(fmt.Sprintf("/proc/%d/stat", pid))
	if err != nil {
		return false
	}
	text := string(data)
	end := strings.LastIndex(text, ")")
	if end < 0 || end+2 >= len(text) {
		return false
	}
	state := text[end+2]
	return state != 'Z' && state != 'X'
}

func waitPIDGone(t *testing.T, pid int) {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for pidAlive(pid) {
		if time.Now().After(deadline) {
			_ = syscall.Kill(pid, syscall.SIGKILL)
			t.Fatalf("process %d is still alive", pid)
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func readRegisterFrame(t *testing.T, conn *websocket.Conn) map[string]any {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	messageType, payload, err := conn.Read(ctx)
	if err != nil {
		t.Errorf("failed to read register frame: %v", err)
		return nil
	}
	if messageType != websocket.MessageText {
		t.Errorf("register frame type = %v, want text", messageType)
		return nil
	}
	var fields map[string]any
	if err := json.Unmarshal(payload, &fields); err != nil {
		t.Errorf("register frame is not JSON: %v; payload=%q", err, payload)
		return nil
	}
	return fields
}

func expectedRegisterEndpoint(t *testing.T, register map[string]any) string {
	t.Helper()
	if register == nil {
		t.Fatal("missing register frame")
	}
	if register["type"] != "register" {
		t.Fatalf("register type = %v, want register", register["type"])
	}
	if register["service"] != testService {
		t.Fatalf("register service = %v, want %s", register["service"], testService)
	}
	if register["provider"] != testProvider {
		t.Fatalf("register provider = %v, want %s", register["provider"], testProvider)
	}
	if len(register) != 6 {
		t.Fatalf("register fields = %v, want exactly type, service, provider, endpoint, expiresAt, candidates", register)
	}
	expiresAt, ok := register["expiresAt"].(float64)
	if !ok || int64(expiresAt) <= time.Now().UnixMilli() {
		t.Fatalf("register expiresAt = %v, want a future epoch-ms value", register["expiresAt"])
	}
	candidates, ok := register["candidates"].([]any)
	if !ok || len(candidates) != 0 {
		t.Fatalf("register candidates = %v, want []", register["candidates"])
	}
	endpoint, _ := register["endpoint"].(string)
	return endpoint
}

func TestRunSpawnsTunnelRegistersEndpointAndKillsProcessTreeOnShutdown(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	directPID := filepath.Join(dir, "direct.pid")
	childPID := filepath.Join(dir, "child.pid")
	script := writeTunnelScript(t, fmt.Sprintf(`
echo $$ > '%s'
sleep 300 &
echo $! > '%s'
printf 'starting tunnel\nhttps://spawn-test.trycloudflare.com\n'
wait
`, directPID, childPID))
	registers := make(chan map[string]any, 1)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReply("lease-1", 1))
		registers <- readRegisterFrame(t, conn)
		holdConnection(conn)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)

	select {
	case register := <-registers:
		if endpoint := expectedRegisterEndpoint(t, register); endpoint != "https://spawn-test.trycloudflare.com" {
			t.Fatalf("register endpoint = %q", endpoint)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("directory did not receive register frame before timeout")
	}
	direct := readPIDFile(t, directPID)
	child := readPIDFile(t, childPID)
	if !pidAlive(child) {
		t.Fatal("fake tunnel child is not running before shutdown")
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, direct)
	waitPIDGone(t, child)
}

func TestRunRestartsTunnelAfterDeathAndRegistersNewEndpoint(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	counter := filepath.Join(dir, "counter")
	firstTrigger := filepath.Join(dir, "trigger")
	secondPID := filepath.Join(dir, "second.pid")
	script := writeTunnelScript(t, fmt.Sprintf(`
count=0
if [ -f '%s' ]; then count=$(cat '%s'); fi
count=$((count + 1))
echo "$count" > '%s'
if [ "$count" -eq 1 ]; then
  printf 'https://one-restart.trycloudflare.com\n'
  while [ ! -f '%s' ]; do sleep 0.02; done
  exit 1
fi
echo $$ > '%s'
printf 'https://two-restart.trycloudflare.com\n'
exec sleep 300
`, counter, counter, counter, firstTrigger, secondPID))
	registers := make(chan map[string]any, 4)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReply("lease-1", 1))
		for {
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			messageType, payload, err := conn.Read(ctx)
			cancel()
			if err != nil {
				return
			}
			if messageType != websocket.MessageText {
				return
			}
			var fields map[string]any
			if err := json.Unmarshal(payload, &fields); err == nil {
				registers <- fields
			}
		}
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	retry := make(chan struct{}, 1)
	options.OnTunnelRetry = func(service string, attempt int, delay time.Duration, err error) {
		select {
		case retry <- struct{}{}:
		default:
		}
	}
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)

	first := waitRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, first); endpoint != "https://one-restart.trycloudflare.com" {
		t.Fatalf("first register endpoint = %q", endpoint)
	}
	if err := os.WriteFile(firstTrigger, nil, 0o600); err != nil {
		t.Fatalf("write trigger: %v", err)
	}
	second := waitRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, second); endpoint != "https://two-restart.trycloudflare.com" {
		t.Fatalf("second register endpoint = %q", endpoint)
	}
	select {
	case <-retry:
	case <-time.After(2 * time.Second):
		t.Fatal("client did not report tunnel restart retry")
	}
	pid := readPIDFile(t, secondPID)
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, pid)
}

func waitRegister(t *testing.T, registers <-chan map[string]any) map[string]any {
	t.Helper()
	select {
	case register := <-registers:
		return register
	case <-time.After(4 * time.Second):
		t.Fatal("register frame was not received before timeout")
		return nil
	}
}

func TestRunDeclaresTCPManifestAndRegistersPinggyTCPEndpoint(t *testing.T) {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			connection, acceptErr := listener.Accept()
			if acceptErr != nil {
				return
			}
			connection.Close()
		}
	}()
	port := listener.Addr().(*net.TCPAddr).Port
	script := writeTunnelScript(t, "printf 'tcp://ssh-termux.pinggy.link:1234\\n'\nexec sleep 300\n")
	registers := make(chan map[string]any, 1)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		manifest := readManifest(t, conn)
		constraints, ok := manifest["constraints"].(map[string]any)
		if !ok || constraints["protocol"] != "tcp" {
			t.Errorf("manifest constraints = %v, want protocol tcp", manifest["constraints"])
		}
		if manifest["upstream"] != fmt.Sprintf("tcp://127.0.0.1:%d", port) {
			t.Errorf("manifest upstream = %v, want tcp://127.0.0.1:%d", manifest["upstream"], port)
		}
		writeJSON(t, conn, leaseReply("lease-tcp", 1))
		registers <- readRegisterFrame(t, conn)
		holdConnection(conn)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	cfg := config.Config{
		DirectoryURL: directory.server.URL,
		GadgetID:     "termux",
		Token:        testToken,
		Services: []config.Service{
			{Name: "ssh-termux", LocalPort: port, Provider: "pinggy", Protocol: "tcp"},
		},
	}
	running := startClient(t, cfg, options)
	register := waitRegister(t, registers)
	if register["provider"] != "pinggy" {
		t.Fatalf("register provider = %v, want pinggy", register["provider"])
	}
	if register["endpoint"] != "tcp://ssh-termux.pinggy.link:1234" {
		t.Fatalf("register endpoint = %v, want tcp://ssh-termux.pinggy.link:1234", register["endpoint"])
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}

func TestRunDoesNotRegisterWhenLocalUpstreamIsUnhealthy(t *testing.T) {
	port := closedLocalPort(t)
	script := writeTunnelScript(t, "printf 'https://unhealthy.trycloudflare.com\\n'\nexec sleep 300\n")
	registers := make(chan map[string]any, 1)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReply("lease-1", 1))
		ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
		defer cancel()
		messageType, payload, err := conn.Read(ctx)
		if err == nil && messageType == websocket.MessageText {
			var fields map[string]any
			if json.Unmarshal(payload, &fields) == nil {
				registers <- fields
			}
		}
		holdConnection(conn)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	options.Tunnel.ProbeTimeout = 100 * time.Millisecond
	options.Tunnel.RestartInitial = 5 * time.Second
	options.Tunnel.RestartMax = 5 * time.Second
	retry := make(chan error, 1)
	options.OnTunnelRetry = func(_ string, _ int, _ time.Duration, err error) {
		select {
		case retry <- err:
		default:
		}
	}
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)
	select {
	case err := <-retry:
		if err == nil || !strings.Contains(err.Error(), "upstream") {
			t.Fatalf("tunnel retry error = %v, want upstream health failure", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("client did not report unhealthy upstream")
	}
	select {
	case register := <-registers:
		t.Fatalf("directory received register for unhealthy upstream: %v", register)
	case <-time.After(150 * time.Millisecond):
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}

func TestRunKillsTunnelOnRevokeCommandAndAcknowledges(t *testing.T) {
	port := startUpstream(t)
	pidFile := filepath.Join(t.TempDir(), "tunnel.pid")
	script := writeTunnelScript(t, fmt.Sprintf(`
echo $$ > '%s'
printf 'https://revoke-test.trycloudflare.com\n'
exec sleep 300
`, pidFile))
	acknowledged := make(chan map[string]any, 1)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReply("lease-1", 1))
		register := readRegisterFrame(t, conn)
		if endpoint := expectedRegisterEndpoint(t, register); endpoint != "https://revoke-test.trycloudflare.com" {
			t.Errorf("register endpoint = %q", endpoint)
		}
		writeJSON(t, conn, map[string]any{
			"type":      "command",
			"commandId": "cmd-1",
			"command":   "revoke",
			"service":   testService,
			"deadline":  time.Now().Add(15 * time.Second).UnixMilli(),
		})
		acknowledged <- readRegisterFrame(t, conn)
		holdConnection(conn)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)
	pid := readPIDFile(t, pidFile)
	select {
	case ack := <-acknowledged:
		if ack == nil || ack["type"] != "command.ack" || ack["commandId"] != "cmd-1" || ack["service"] != testService {
			t.Fatalf("ack frame = %v, want command.ack for cmd-1/%s", ack, testService)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("directory did not receive command.ack before timeout")
	}
	waitPIDGone(t, pid)
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}
