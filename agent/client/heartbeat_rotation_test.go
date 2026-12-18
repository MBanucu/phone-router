package client_test

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/coder/websocket"
)

func leaseReplyAt(leaseID string, generation int64, rotateBy int64) map[string]any {
	return map[string]any{
		"admitted": true,
		"lease": map[string]any{
			"leaseId":    leaseID,
			"generation": generation,
			"rotateBy":   rotateBy,
		},
	}
}

func readFrameMap(t *testing.T, conn *websocket.Conn, timeout time.Duration) map[string]any {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	messageType, payload, err := conn.Read(ctx)
	if err != nil {
		t.Errorf("read frame: %v", err)
		return nil
	}
	if messageType != websocket.MessageText {
		t.Errorf("frame type = %v, want text", messageType)
		return nil
	}
	var fields map[string]any
	if err := json.Unmarshal(payload, &fields); err != nil {
		t.Errorf("frame is not JSON: %v; payload=%q", err, payload)
		return nil
	}
	return fields
}

type timedFrame struct {
	at     time.Time
	fields map[string]any
}

func streamFrames(conn *websocket.Conn, frames chan<- timedFrame) {
	defer close(frames)
	for {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		messageType, payload, err := conn.Read(ctx)
		cancel()
		if err != nil {
			return
		}
		if messageType != websocket.MessageText {
			return
		}
		var fields map[string]any
		if err := json.Unmarshal(payload, &fields); err != nil {
			return
		}
		frames <- timedFrame{at: time.Now(), fields: fields}
	}
}

func counterTunnelScript(t *testing.T, dir, firstEndpoint, secondEndpoint string) string {
	t.Helper()
	counter := filepath.Join(dir, "counter")
	firstPID := filepath.Join(dir, "first.pid")
	secondPID := filepath.Join(dir, "second.pid")
	return writeTunnelScript(t, fmt.Sprintf(`
count=0
if [ -f '%s' ]; then count=$(cat '%s'); fi
count=$((count + 1))
echo "$count" > '%s'
if [ "$count" -eq 1 ]; then
  echo $$ > '%s'
  printf '%s\n'
  exec sleep 300
fi
echo $$ > '%s'
printf '%s\n'
exec sleep 300
`, counter, counter, counter, firstPID, firstEndpoint, secondPID, secondEndpoint))
}

func TestRunSendsHeartbeatsEveryThirdOfLeaseInterval(t *testing.T) {
	port := startUpstream(t)
	script := writeTunnelScript(t, "printf 'https://heartbeat.trycloudflare.com\\n'\nexec sleep 300\n")
	leaseWindow := 3 * time.Second
	registered := make(chan struct{}, 1)
	frames := make(chan timedFrame, 16)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReplyAt("lease-hb", 1, time.Now().Add(leaseWindow).UnixMilli()))
		stream := make(chan timedFrame, 16)
		go streamFrames(conn, stream)
		select {
		case frame := <-stream:
			if frame.fields["type"] == "register" {
				registered <- struct{}{}
			}
			frames <- frame
		case <-time.After(5 * time.Second):
			return
		}
		for frame := range stream {
			frames <- frame
		}
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)
	select {
	case <-registered:
	case <-time.After(3 * time.Second):
		t.Fatal("directory did not receive register before timeout")
	}

	var heartbeats []timedFrame
	deadline := time.After(4 * time.Second)
	for len(heartbeats) < 2 {
		select {
		case frame := <-frames:
			if frame.fields["type"] != "heartbeat" {
				continue
			}
			if len(frame.fields) != 4 {
				t.Fatalf("heartbeat fields = %v, want exactly type, service, generation, health", frame.fields)
			}
			if frame.fields["service"] != testService {
				t.Fatalf("heartbeat service = %v, want %s", frame.fields["service"], testService)
			}
			if frame.fields["generation"] != float64(1) {
				t.Fatalf("heartbeat generation = %v, want 1", frame.fields["generation"])
			}
			if frame.fields["health"] != "healthy" {
				t.Fatalf("heartbeat health = %v, want healthy", frame.fields["health"])
			}
			heartbeats = append(heartbeats, frame)
		case <-deadline:
			t.Fatalf("received %d heartbeats before timeout, want 2", len(heartbeats))
		}
	}
	gap := heartbeats[1].at.Sub(heartbeats[0].at)
	minimum := leaseWindow / 3 / 2
	maximum := leaseWindow / 3 * 3
	if gap < minimum || gap > maximum {
		t.Fatalf("heartbeat gap = %s, want about %s", gap, leaseWindow/3)
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}

func TestRunRotatesOnCommandAckAfterRegisterAndRetiresOldTunnel(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	script := counterTunnelScript(
		t, dir, "https://first-rotate.trycloudflare.com", "https://second-rotate.trycloudflare.com")
	firstPID := filepath.Join(dir, "first.pid")
	secondPID := filepath.Join(dir, "second.pid")
	frames := make(chan timedFrame, 32)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReplyAt("lease-rotate", 1, time.Now().Add(60*time.Second).UnixMilli()))
		stream := make(chan timedFrame, 32)
		go streamFrames(conn, stream)
		for frame := range stream {
			frames <- frame
			if frame.fields["type"] == "register" {
				writeJSON(t, conn, map[string]any{
					"type":      "command",
					"commandId": "cmd-rotate",
					"command":   "rotate-now",
					"service":   testService,
					"deadline":  time.Now().Add(10 * time.Second).UnixMilli(),
				})
				break
			}
		}
		for frame := range stream {
			frames <- frame
		}
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)

	first := waitRegisterFrame(t, frames)
	if endpoint := expectedRegisterEndpoint(t, first); endpoint != "https://first-rotate.trycloudflare.com" {
		t.Fatalf("first register endpoint = %q", endpoint)
	}
	oldPID := readPIDFile(t, firstPID)

	var newRegisterIndex, ackIndex = -1, -1
	var ack map[string]any
	for index := 0; ack == nil; index++ {
		var frame timedFrame
		select {
		case frame = <-frames:
		case <-time.After(5 * time.Second):
			t.Fatal("did not receive new register and command.ack before timeout")
		}
		switch frame.fields["type"] {
		case "register":
			if endpoint := expectedRegisterEndpoint(t, frame.fields); endpoint != "https://second-rotate.trycloudflare.com" {
				t.Fatalf("rotated register endpoint = %q", endpoint)
			}
			newRegisterIndex = index
		case "command.ack":
			ack = frame.fields
			ackIndex = index
		}
	}
	if newRegisterIndex < 0 || newRegisterIndex >= ackIndex {
		t.Fatalf("register index = %d, ack index = %d; want register before command.ack", newRegisterIndex, ackIndex)
	}
	if ack["commandId"] != "cmd-rotate" || ack["service"] != testService || len(ack) != 3 {
		t.Fatalf("ack frame = %v, want command.ack for cmd-rotate/%s", ack, testService)
	}
	newPID := readPIDFile(t, secondPID)
	if !pidAlive(newPID) {
		t.Fatal("replacement tunnel is not running after rotation")
	}
	waitPIDGone(t, oldPID)
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, newPID)
}

func waitRegisterFrame(t *testing.T, frames <-chan timedFrame) map[string]any {
	t.Helper()
	deadline := time.After(4 * time.Second)
	for {
		select {
		case frame := <-frames:
			if frame.fields["type"] == "register" {
				return frame.fields
			}
		case <-deadline:
			t.Fatal("register frame was not received before timeout")
			return nil
		}
	}
}

func TestRunRotatesTunnelAtLeaseDeadline(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	script := counterTunnelScript(
		t, dir, "https://first-deadline.trycloudflare.com", "https://second-deadline.trycloudflare.com")
	firstPID := filepath.Join(dir, "first.pid")
	secondPID := filepath.Join(dir, "second.pid")
	leaseWindow := 900 * time.Millisecond
	leases := make(chan time.Time, 1)
	registers := make(chan timedFrame, 8)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		leases <- time.Now()
		writeJSON(t, conn, leaseReplyAt("lease-deadline", 1, time.Now().Add(leaseWindow).UnixMilli()))
		stream := make(chan timedFrame, 32)
		go streamFrames(conn, stream)
		for frame := range stream {
			if frame.fields["type"] == "register" {
				registers <- frame
			}
		}
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)

	first := waitTimedRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, first.fields); endpoint != "https://first-deadline.trycloudflare.com" {
		t.Fatalf("first register endpoint = %q", endpoint)
	}
	oldPID := readPIDFile(t, firstPID)
	second := waitTimedRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, second.fields); endpoint != "https://second-deadline.trycloudflare.com" {
		t.Fatalf("deadline register endpoint = %q", endpoint)
	}
	if elapsed := second.at.Sub(first.at); elapsed < leaseWindow/2 {
		t.Fatalf("deadline rotation happened after %s, want near %s", elapsed, leaseWindow)
	}
	newPID := readPIDFile(t, secondPID)
	waitPIDGone(t, oldPID)
	if !pidAlive(newPID) {
		t.Fatal("deadline replacement tunnel is not running")
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, newPID)
}

func waitTimedRegister(t *testing.T, registers <-chan timedFrame) timedFrame {
	t.Helper()
	select {
	case register := <-registers:
		return register
	case <-time.After(5 * time.Second):
		t.Fatal("register frame was not received before timeout")
		return timedFrame{}
	}
}

func TestRunExecutesSuperviseProviderOrderAndAcks(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	initialScript := writeTunnelScript(t, fmt.Sprintf(`
echo $$ > '%s'
printf 'https://initial-supervise.trycloudflare.com\n'
exec sleep 300
`, filepath.Join(dir, "initial.pid")))
	failScript := writeTunnelScript(t, "exit 1\n")
	supervisedPID := filepath.Join(dir, "supervised.pid")
	successScript := writeTunnelScript(t, fmt.Sprintf(`
echo $$ > '%s'
printf 'https://ordered.serveo.net\n'
exec sleep 300
`, supervisedPID))
	frames := make(chan timedFrame, 32)
	var providersMu sync.Mutex
	var providers []string
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReplyAt("lease-supervise", 1, time.Now().Add(60*time.Second).UnixMilli()))
		stream := make(chan timedFrame, 32)
		go streamFrames(conn, stream)
		for frame := range stream {
			frames <- frame
			if frame.fields["type"] == "register" {
				writeJSON(t, conn, map[string]any{
					"type":      "command",
					"commandId": "cmd-supervise",
					"command":   "supervise",
					"service":   testService,
					"deadline":  time.Now().Add(10 * time.Second).UnixMilli(),
					"providers": []string{"pinggy", "serveo"},
				})
				break
			}
		}
		for frame := range stream {
			frames <- frame
		}
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(initialScript)
	options.Tunnel.Command = func(service config.Service, _ string) ([]string, error) {
		if service.Provider == "pinggy" || service.Provider == "serveo" {
			providersMu.Lock()
			if len(providers) == 0 || providers[len(providers)-1] != service.Provider {
				providers = append(providers, service.Provider)
			}
			providersMu.Unlock()
		}
		switch service.Provider {
		case "cloudflare-quick":
			return []string{initialScript}, nil
		case "pinggy":
			return []string{failScript}, nil
		case "serveo":
			return []string{successScript}, nil
		default:
			return nil, fmt.Errorf("unsupported provider %s", service.Provider)
		}
	}
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)

	first := waitRegisterFrame(t, frames)
	if endpoint := expectedRegisterEndpoint(t, first); endpoint != "https://initial-supervise.trycloudflare.com" {
		t.Fatalf("initial register endpoint = %q", endpoint)
	}
	oldPID := readPIDFile(t, filepath.Join(dir, "initial.pid"))

	var newRegisterIndex, ackIndex = -1, -1
	var ack map[string]any
	for index := 0; ack == nil; index++ {
		var frame timedFrame
		select {
		case frame = <-frames:
		case <-time.After(5 * time.Second):
			t.Fatal("did not receive supervised register and command.ack before timeout")
		}
		switch frame.fields["type"] {
		case "register":
			if frame.fields["provider"] != "serveo" || frame.fields["service"] != testService {
				t.Fatalf("supervised register = %v, want serveo for %s", frame.fields, testService)
			}
			if endpoint, _ := frame.fields["endpoint"].(string); endpoint != "https://ordered.serveo.net" {
				t.Fatalf("supervised register endpoint = %q, want https://ordered.serveo.net", endpoint)
			}
			newRegisterIndex = index
		case "command.ack":
			ack = frame.fields
			ackIndex = index
		}
	}
	if newRegisterIndex < 0 || newRegisterIndex >= ackIndex {
		t.Fatalf("register index = %d, ack index = %d; want register before command.ack", newRegisterIndex, ackIndex)
	}
	if ack["commandId"] != "cmd-supervise" || ack["service"] != testService {
		t.Fatalf("ack frame = %v, want command.ack for cmd-supervise/%s", ack, testService)
	}
	providersMu.Lock()
	attempted := append([]string(nil), providers...)
	providersMu.Unlock()
	if strings.Join(attempted, ",") != "pinggy,serveo" {
		t.Fatalf("supervise provider attempts = %v, want [pinggy serveo]", attempted)
	}
	waitPIDGone(t, oldPID)
	newPID := readPIDFile(t, supervisedPID)
	if !pidAlive(newPID) {
		t.Fatal("supervised tunnel is not running after order execution")
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, newPID)
}

func TestRunReconnectsAndReregistersLiveTunnelAfterHeartbeatDrop(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	counter := filepath.Join(dir, "counter")
	pidFile := filepath.Join(dir, "tunnel.pid")
	script := writeTunnelScript(t, fmt.Sprintf(`
count=0
if [ -f '%s' ]; then count=$(cat '%s'); fi
count=$((count + 1))
echo "$count" > '%s'
echo $$ > '%s'
printf 'https://reconnect-live.trycloudflare.com\n'
exec sleep 300
`, counter, counter, counter, pidFile))
	registers := make(chan map[string]any, 4)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		rotateBy := time.Now().Add(60 * time.Second)
		if connection == 1 {
			rotateBy = time.Now().Add(600 * time.Millisecond)
		}
		writeJSON(t, conn, leaseReplyAt(fmt.Sprintf("lease-reconnect-%d", connection), int64(connection), rotateBy.UnixMilli()))
		stream := make(chan timedFrame, 32)
		go streamFrames(conn, stream)
		sawHeartbeat := false
		for frame := range stream {
			switch frame.fields["type"] {
			case "register":
				registers <- frame.fields
			case "heartbeat":
				sawHeartbeat = true
			}
			if connection == 1 && sawHeartbeat {
				conn.CloseNow()
				return
			}
		}
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)

	first := waitRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, first); endpoint != "https://reconnect-live.trycloudflare.com" {
		t.Fatalf("first register endpoint = %q", endpoint)
	}
	pid := readPIDFile(t, pidFile)
	second := waitRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, second); endpoint != "https://reconnect-live.trycloudflare.com" {
		t.Fatalf("reconnect register endpoint = %q", endpoint)
	}
	data, err := os.ReadFile(counter)
	if err != nil {
		t.Fatalf("read spawn counter: %v", err)
	}
	if strings.TrimSpace(string(data)) != "1" {
		t.Fatalf("tunnel spawn count after reconnect = %q, want 1", strings.TrimSpace(string(data)))
	}
	if !pidAlive(pid) {
		t.Fatal("live tunnel died across control reconnect")
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, pid)
}

func TestRunIgnoresPastRotateByAsClockSkew(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	counter := filepath.Join(dir, "counter")
	script := writeTunnelScript(t, fmt.Sprintf(`
count=0
if [ -f '%s' ]; then count=$(cat '%s'); fi
count=$((count + 1))
echo "$count" > '%s'
printf 'https://skew-guard.trycloudflare.com\n'
exec sleep 300
`, counter, counter, counter))
	registers := make(chan map[string]any, 4)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		writeJSON(t, conn, leaseReplyAt("lease-skew", 1, 1_700_000_900_000))
		stream := make(chan timedFrame, 16)
		go streamFrames(conn, stream)
		for frame := range stream {
			if frame.fields["type"] == "register" {
				registers <- frame.fields
			}
		}
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig(directory.server.URL, port), options)
	select {
	case <-registers:
	case <-time.After(3 * time.Second):
		t.Fatal("directory did not receive initial register")
	}
	select {
	case extra := <-registers:
		t.Fatalf("received unexpected rotation register for skewed rotateBy: %v", extra)
	case <-time.After(400 * time.Millisecond):
	}
	data, err := os.ReadFile(counter)
	if err != nil {
		t.Fatalf("read spawn counter: %v", err)
	}
	if strings.TrimSpace(string(data)) != "1" {
		t.Fatalf("tunnel spawn count = %q, want 1", strings.TrimSpace(string(data)))
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}
