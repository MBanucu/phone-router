package client_test

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/client"
	"github.com/MBanucu/phone-router/agent/config"
	"github.com/coder/websocket"
)

func onDemandConfig(directoryURL string, localPort int) config.Config {
	cfg := tunnelConfig(directoryURL, localPort)
	cfg.Services[0].OnDemand = true
	return cfg
}

func TestRunOnDemandServiceDefersTunnelUntilLeaseRequestAndReusesEndpoint(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	counter := filepath.Join(dir, "launches")
	script := writeTunnelScript(t, `
if [ -f `+counter+` ]; then echo x >> `+counter+`; else echo x > `+counter+`; fi
printf 'https://ondemand.trycloudflare.com\n'
exec sleep 300
`)
	frames := make(chan map[string]any, 4)
	admitted := make(chan struct{}, 1)
	sendRequests := make(chan struct{})
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReplyAt("lease-ondemand", 7, time.Now().Add(60*time.Second).UnixMilli()))
		select {
		case admitted <- struct{}{}:
		default:
		}
		select {
		case <-sendRequests:
		case <-time.After(5 * time.Second):
			t.Error("test did not release lease requests")
			return
		}

		writeJSON(t, conn, map[string]any{
			"type":      "lease.request",
			"requestId": "req-1",
			"service":   testService,
			"deadline":  time.Now().Add(5 * time.Second).UnixMilli(),
		})
		frames <- readFrameMap(t, conn, 4*time.Second)

		writeJSON(t, conn, map[string]any{
			"type":      "lease.request",
			"requestId": "req-2",
			"service":   testService,
			"deadline":  time.Now().Add(5 * time.Second).UnixMilli(),
		})
		frames <- readFrameMap(t, conn, 4*time.Second)

		writeJSON(t, conn, map[string]any{
			"type":      "lease.request",
			"requestId": "req-3",
			"service":   "missing",
			"deadline":  time.Now().Add(5 * time.Second).UnixMilli(),
		})
		frames <- readFrameMap(t, conn, 2*time.Second)

		writeJSON(t, conn, map[string]any{
			"type":      "lease.request",
			"requestId": "req-4",
			"service":   testService,
			"deadline":  time.Now().Add(-time.Second).UnixMilli(),
		})
		frames <- readFrameMap(t, conn, 2*time.Second)
		holdConnection(conn)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, onDemandConfig(directory.server.URL, port), options)
	select {
	case <-admitted:
	case <-time.After(3 * time.Second):
		t.Fatal("agent did not admit before timeout")
	}
	if data, readErr := os.ReadFile(counter); readErr == nil && len(data) > 0 {
		frames <- map[string]any{"unexpected": "tunnel launched before lease request"}
	}
	close(sendRequests)

	first := waitFrameField(t, frames, "lease.response")
	assertLeaseResponse(t, first, "req-1", "https://ondemand.trycloudflare.com", 7)
	if data, _ := os.ReadFile(counter); strings.Count(string(data), "x") != 1 {
		t.Fatalf("tunnel launches after first request = %q, want exactly one", string(data))
	}
	second := waitFrameField(t, frames, "lease.response")
	assertLeaseResponse(t, second, "req-2", "https://ondemand.trycloudflare.com", 7)
	if data, _ := os.ReadFile(counter); strings.Count(string(data), "x") != 1 {
		t.Fatalf("tunnel launches after reuse request = %q, want exactly one", string(data))
	}
	missing := waitFrameField(t, frames, "lease.error")
	if missing["requestId"] != "req-3" || missing["service"] != "missing" || missing["code"] != "not_found" {
		t.Fatalf("missing-service error = %v, want lease.error not_found for req-3/missing", missing)
	}
	expired := waitFrameField(t, frames, "lease.error")
	if expired["requestId"] != "req-4" || expired["service"] != testService || expired["code"] != "unavailable" {
		t.Fatalf("expired-request error = %v, want lease.error unavailable for req-4", expired)
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}

func TestRunLeaseRequestFailsClosedWhenTunnelCannotStart(t *testing.T) {
	port := closedLocalPort(t)
	script := writeTunnelScript(t, "printf 'https://unavailable.trycloudflare.com\\n'\nexec sleep 300\n")
	reply := make(chan map[string]any, 1)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		readManifest(t, conn)
		writeJSON(t, conn, leaseReplyAt("lease-fail", 1, time.Now().Add(60*time.Second).UnixMilli()))
		writeJSON(t, conn, map[string]any{
			"type":      "lease.request",
			"requestId": "req-fail",
			"service":   testService,
			"deadline":  time.Now().Add(3 * time.Second).UnixMilli(),
		})
		reply <- readFrameMap(t, conn, 4*time.Second)
		holdConnection(conn)
	})
	options := fastOptions(nil)
	tunnel := tunnelOptions(script)
	tunnel.ProbeTimeout = 100 * time.Millisecond
	tunnel.ProbeAttempts = 1
	tunnel.RestartInitial = 5 * time.Second
	tunnel.RestartMax = 5 * time.Second
	options.Tunnel = tunnel
	running := startClient(t, onDemandConfig(directory.server.URL, port), options)

	select {
	case frame := <-reply:
		if frame["type"] != "lease.error" || frame["requestId"] != "req-fail" ||
			frame["service"] != testService || frame["code"] != "unavailable" {
			t.Fatalf("frame = %v, want lease.error unavailable for req-fail", frame)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("directory did not receive lease.error before timeout")
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}

func TestRunRejectsMalformedLeaseRequestFrameFailClosed(t *testing.T) {
	malformed := map[string]string{
		"missing deadline": `{"type":"lease.request","requestId":"r","service":"herdr"}`,
		"bad service":      `{"type":"lease.request","requestId":"r","service":"bad name","deadline":1}`,
		"zero deadline":    `{"type":"lease.request","requestId":"r","service":"herdr","deadline":0}`,
		"unknown field":    `{"type":"lease.request","requestId":"r","service":"herdr","deadline":1,"extra":true}`,
	}
	for name, payload := range malformed {
		t.Run(name, func(t *testing.T) {
			directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
				readManifest(t, conn)
				writeJSON(t, conn, leaseReplyAt("lease-bad", 1, time.Now().Add(60*time.Second).UnixMilli()))
				writeText(t, conn, payload)
				holdConnection(conn)
			})
			running := startClient(t, onDemandConfig(directory.server.URL, testPort), fastOptions(nil))
			err := waitError(t, running.result, 2*time.Second)
			var protocolErr *client.ProtocolError
			if !errors.As(err, &protocolErr) {
				t.Fatalf("Run error = %v (%T), want *client.ProtocolError", err, err)
			}
			if got := directory.connections.Load(); got != 1 {
				t.Fatalf("connections after malformed lease request = %d, want 1", got)
			}
		})
	}
}

func waitFrameField(t *testing.T, frames <-chan map[string]any, field string) map[string]any {
	t.Helper()
	deadline := time.After(5 * time.Second)
	for {
		select {
		case frame := <-frames:
			if frame == nil {
				t.Fatal("received nil frame")
			}
			if unexpected, ok := frame["unexpected"]; ok {
				t.Fatalf("unexpected frame before lease request: %v", unexpected)
			}
			if frame["type"] == field {
				return frame
			}
		case <-deadline:
			t.Fatalf("did not receive frame with type %q before timeout", field)
			return nil
		}
	}
}

func assertLeaseResponse(
	t *testing.T,
	frame map[string]any,
	requestID string,
	endpoint string,
	generation int64) {
	t.Helper()
	if frame["type"] != "lease.response" || frame["requestId"] != requestID ||
		frame["service"] != testService || frame["provider"] != testProvider ||
		frame["endpoint"] != endpoint || len(frame) != 7 {
		t.Fatalf("lease response = %v, want 7 fields for %s/%s/%s", frame, requestID, endpoint, testProvider)
	}
	if got, ok := frame["generation"].(float64); !ok || int64(got) != generation {
		t.Fatalf("lease response generation = %v, want %d", frame["generation"], generation)
	}
	expiresAt, ok := frame["expiresAt"].(float64)
	if !ok || int64(expiresAt) <= time.Now().UnixMilli() {
		t.Fatalf("lease response expiresAt = %v, want future epoch ms", frame["expiresAt"])
	}
	if raw, err := json.Marshal(frame); err != nil || strings.Contains(string(raw), testToken) {
		t.Fatal("lease response leaked token or failed to encode")
	}
}
