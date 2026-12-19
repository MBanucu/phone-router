package client_test

import (
	"context"
	"net/http"
	"testing"
	"time"

	"github.com/coder/websocket"
)

func TestRunAnswersLeaseRequestWithRunningEndpointAndFailsClosed(t *testing.T) {
	port := startUpstream(t)
	script := writeTunnelScript(t, "printf 'https://lease-reply.trycloudflare.com\\n'\nexec sleep 300\n")
	replied := make(chan struct{}, 1)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReplyAt("lease-protocol", 1, time.Now().Add(time.Minute).UnixMilli()))
		register := readRegisterFrame(t, conn)
		endpoint, _ := register["endpoint"].(string)
		expiresAt := int64(register["expiresAt"].(float64))

		writeJSON(t, conn, map[string]any{
			"type":      "lease.request",
			"requestId": "req-running",
			"service":   testService,
			"deadline":  time.Now().Add(5 * time.Second).UnixMilli(),
		})
		response := readFrameMap(t, conn, 3*time.Second)
		if response == nil {
			return
		}
		if len(response) != 7 || response["type"] != "lease.response" ||
			response["requestId"] != "req-running" || response["service"] != testService ||
			response["provider"] != testProvider || response["endpoint"] != endpoint ||
			response["generation"] != float64(1) || int64(response["expiresAt"].(float64)) != expiresAt {
			t.Errorf("lease response = %v, want running endpoint %s expiresAt %d", response, endpoint, expiresAt)
		}

		writeJSON(t, conn, map[string]any{
			"type":      "lease.request",
			"requestId": "req-missing",
			"service":   "missing",
			"deadline":  time.Now().Add(5 * time.Second).UnixMilli(),
		})
		missing := readFrameMap(t, conn, 3*time.Second)
		if missing == nil {
			return
		}
		if len(missing) != 5 || missing["type"] != "lease.error" ||
			missing["requestId"] != "req-missing" || missing["service"] != "missing" ||
			missing["code"] != "not_found" || missing["reason"] != "service not configured" {
			t.Errorf("missing service lease error = %v", missing)
		}

		writeJSON(t, conn, map[string]any{
			"type":      "lease.request",
			"requestId": "req-late",
			"service":   testService,
			"deadline":  int64(1),
		})
		late := readFrameMap(t, conn, 3*time.Second)
		if late == nil {
			return
		}
		if len(late) != 5 || late["type"] != "lease.error" ||
			late["requestId"] != "req-late" || late["code"] != "unavailable" ||
			late["reason"] != "request deadline passed" {
			t.Errorf("late lease error = %v", late)
		}
		replied <- struct{}{}
		holdConnection(conn)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)
	select {
	case <-replied:
	case <-time.After(5 * time.Second):
		t.Fatal("client did not answer lease requests before timeout")
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}
