package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/coder/websocket"
)

func TestRunPublishesSSHServiceThroughRegistrarAndPublishPath(t *testing.T) {
	const apiKey = "registrar-api-secret"
	publishes := make(chan map[string]any, 2)
	manifests := make(chan map[string]any, 2)
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		switch request.URL.Path {
		case "/_publish":
			if got := request.Header.Get("Authorization"); got != "Bearer "+cliToken {
				http.Error(writer, "unauthorized", http.StatusUnauthorized)
				return
			}
			var fields map[string]any
			if err := json.NewDecoder(request.Body).Decode(&fields); err != nil {
				http.Error(writer, "bad", http.StatusBadRequest)
				return
			}
			publishes <- fields
			writer.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(writer).Encode(map[string]any{
				"name":       fields["name"],
				"origin":     fields["origin"],
				"generation": fields["generation"],
				"expiresAt":  int64(1900000000000),
			})
		case "/_agent":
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
			manifests <- manifest
			writeJSONFrame(t, conn, ctx, map[string]any{
				"admitted": true,
				"lease": map[string]any{
					"leaseId": "ssh-publish-lease", "generation": 1,
					"rotateBy": time.Now().Add(10 * time.Minute).UnixMilli(),
				},
			})
			for {
				if _, _, err := conn.Read(ctx); err != nil {
					return
				}
			}
		default:
			http.NotFound(writer, request)
		}
	}))
	t.Cleanup(server.Close)

	dnsAddr := fmt.Sprintf("127.0.0.1:%d", reserveLoopbackPort(t))
	apiAddr := fmt.Sprintf("127.0.0.1:%d", reserveLoopbackPort(t))
	dir := t.TempDir()
	writeCLIFile(t, dir, "registrar.key", apiKey+"\n")
	configPath := writeCLIFile(t, dir, "agent.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "phone-herdr",
  "registrar": {
    "hostname": "domain-register.dir",
    "dnsListen": %q,
    "apiListen": %q,
    "apiKeyFile": "registrar.key"
  },
  "services": [
    {"name": "ssh.dir", "localPort": 8022, "provider": "pinggy", "protocol": "tcp", "onDemand": true, "publish": true}
  ]
}`, server.URL, dnsAddr, apiAddr))
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(ctx, []string{"--config", configPath}, tokenEnv, stdout, stderr)
	}()
	waitForOutput(t, stdout, "published name=ssh.dir origin=127.0.0.1:8022")

	select {
	case publish := <-publishes:
		if publish["action"] != "register" || publish["name"] != "ssh.dir" ||
			publish["origin"] != "127.0.0.1:8022" || publish["generation"] != float64(1) ||
			publish["ttlSeconds"] != float64(31536000) {
			t.Fatalf("publish request = %v", publish)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("directory did not receive publish declaration")
	}
	select {
	case manifest := <-manifests:
		if manifest["type"] != "manifest" || manifest["service"] != "ssh.dir" ||
			manifest["upstream"] != "tcp://127.0.0.1:8022" {
			t.Fatalf("manifest = %v", manifest)
		}
		if constraints, ok := manifest["constraints"].(map[string]any); !ok ||
			constraints["protocol"] != "tcp" {
			t.Fatalf("manifest constraints = %v, want tcp protocol", manifest["constraints"])
		}
	case <-time.After(2 * time.Second):
		t.Fatal("directory did not receive ssh.dir manifest")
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

func TestRunFailsClosedWhenSSHPublishDeclarationIsRejected(t *testing.T) {
	var agentConnected atomic.Bool
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.URL.Path == "/_agent" {
			agentConnected.Store(true)
		}
		if request.URL.Path != "/_publish" {
			http.NotFound(writer, request)
			return
		}
		http.Error(writer, "conflict", http.StatusConflict)
	}))
	t.Cleanup(server.Close)

	dnsAddr := fmt.Sprintf("127.0.0.1:%d", reserveLoopbackPort(t))
	apiAddr := fmt.Sprintf("127.0.0.1:%d", reserveLoopbackPort(t))
	dir := t.TempDir()
	writeCLIFile(t, dir, "registrar.key", "registrar-secret\n")
	configPath := writeCLIFile(t, dir, "agent.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "phone-herdr",
  "registrar": {
    "hostname": "domain-register.dir",
    "dnsListen": %q,
    "apiListen": %q,
    "apiKeyFile": "registrar.key"
  },
  "services": [
    {"name": "ssh.dir", "localPort": 8022, "provider": "pinggy", "protocol": "tcp", "onDemand": true, "publish": true}
  ]
}`, server.URL, dnsAddr, apiAddr))
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	code := runContext(ctx, []string{"--config", configPath}, tokenEnv, stdout, stderr)
	if code != 1 {
		t.Fatalf("run exit code = %d, want 1; stdout: %s stderr: %s", code, stdout.String(), stderr.String())
	}
	if agentConnected.Load() {
		t.Fatal("agent connected to directory after publish declaration failed")
	}
	if !strings.Contains(stderr.String(), "publish") {
		t.Fatalf("stderr = %q, want publish failure", stderr.String())
	}
	if strings.Contains(stdout.String()+stderr.String(), "registrar-secret") ||
		strings.Contains(stdout.String()+stderr.String(), cliToken) {
		t.Fatal("agent failure output leaked a secret")
	}
}
