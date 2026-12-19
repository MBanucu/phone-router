package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

func TestRunOnDemandServiceAnswersDirectoryLeaseRequestLazily(t *testing.T) {
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		fmt.Fprint(writer, "ok")
	}))
	t.Cleanup(upstream.Close)
	upstreamPort := upstream.Listener.Addr().(*net.TCPAddr).Port
	dir := t.TempDir()
	marker := filepath.Join(dir, "launched")
	binDir := t.TempDir()
	cloudflared := writeCLIFile(t, binDir, "cloudflared", fmt.Sprintf(
		"#!/bin/sh\necho launched > '%s'\nprintf 'starting\\nhttps://ondemand-cli.trycloudflare.com\\n'\nexec sleep 300\n",
		marker))
	if err := os.Chmod(cloudflared, 0o755); err != nil {
		t.Fatalf("chmod fake cloudflared: %v", err)
	}
	t.Setenv("PATH", binDir+string(os.PathListSeparator)+os.Getenv("PATH"))

	admitted := make(chan struct{}, 1)
	sendRequest := make(chan struct{})
	responses := make(chan map[string]any, 1)
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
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
		if json.Unmarshal(payload, &manifest) != nil || manifest["type"] != "manifest" ||
			manifest["service"] != "site.dir" {
			t.Errorf("manifest = %s, want site.dir manifest", payload)
			return
		}
		writeJSONFrame(t, conn, ctx, map[string]any{
			"admitted": true,
			"lease": map[string]any{
				"leaseId": "lease-cli", "generation": 3,
				"rotateBy": time.Now().Add(time.Minute).UnixMilli(),
			},
		})
		select {
		case admitted <- struct{}{}:
		default:
		}
		select {
		case <-sendRequest:
		case <-ctx.Done():
			return
		}
		writeJSONFrame(t, conn, ctx, map[string]any{
			"type": "lease.request", "requestId": "cli-req",
			"service": "site.dir", "deadline": time.Now().Add(5 * time.Second).UnixMilli(),
		})
		messageType, payload, err = conn.Read(ctx)
		if err != nil || messageType != websocket.MessageText {
			t.Errorf("read lease response failed: type=%v err=%v", messageType, err)
			return
		}
		var response map[string]any
		if err := json.Unmarshal(payload, &response); err != nil {
			t.Errorf("lease response is not JSON: %v", err)
			return
		}
		responses <- response
		for {
			if _, _, err := conn.Read(context.Background()); err != nil {
				return
			}
		}
	}))
	t.Cleanup(server.Close)

	configPath := writeCLIFile(t, dir, "agent.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "laptop-1",
  "services": [{"name": "site.dir", "localPort": %d, "provider": "cloudflare-quick", "onDemand": true}]
}`, server.URL, upstreamPort))
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(ctx, []string{"--config", configPath}, tokenEnv, stdout, stderr)
	}()
	select {
	case <-admitted:
	case <-time.After(3 * time.Second):
		t.Fatal("agent did not connect and admit before timeout")
	}
	if _, err := os.Stat(marker); err == nil {
		t.Fatal("on-demand tunnel launched before directory lease request")
	}
	close(sendRequest)
	var response map[string]any
	select {
	case response = <-responses:
	case <-time.After(4 * time.Second):
		t.Fatal("directory did not receive lease response before timeout")
	}
	if response["type"] != "lease.response" || response["requestId"] != "cli-req" ||
		response["service"] != "site.dir" || response["provider"] != "cloudflare-quick" ||
		response["endpoint"] != "https://ondemand-cli.trycloudflare.com" {
		t.Fatalf("lease response = %v", response)
	}
	if got, ok := response["generation"].(float64); !ok || int64(got) != 3 {
		t.Fatalf("lease response generation = %v, want 3", response["generation"])
	}
	if _, err := os.Stat(marker); err != nil {
		t.Fatalf("fake tunnel did not launch after lease request: %v", err)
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
	if strings.Contains(combined, cliToken) {
		t.Fatal("agent output leaked the token")
	}
}
