package client_test

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/client"
	"github.com/coder/websocket"
)

// outageDirectory is a fake directory server that can be stopped and restarted
// on the same loopback address to simulate the phone being unreachable.
type outageDirectory struct {
	t           *testing.T
	addr        string
	handler     handlerFunc
	connections atomic.Int32
	mu          sync.Mutex
	server      *http.Server
	conns       map[*websocket.Conn]struct{}
}

func newOutageDirectory(t *testing.T, handler handlerFunc) *outageDirectory {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen fake directory: %v", err)
	}
	directory := &outageDirectory{
		t:       t,
		addr:    listener.Addr().String(),
		handler: handler,
		conns:   make(map[*websocket.Conn]struct{}),
	}
	directory.serve(listener)
	t.Cleanup(directory.stop)
	return directory
}

func (d *outageDirectory) serve(listener net.Listener) {
	server := &http.Server{Handler: http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		conn, err := websocket.Accept(writer, request, nil)
		if err != nil {
			return
		}
		d.mu.Lock()
		if d.server == nil {
			d.mu.Unlock()
			conn.CloseNow()
			return
		}
		d.conns[conn] = struct{}{}
		d.mu.Unlock()
		defer func() {
			d.mu.Lock()
			delete(d.conns, conn)
			d.mu.Unlock()
			conn.CloseNow()
		}()
		number := int(d.connections.Add(1))
		d.handler(request, conn, number)
	})}
	d.mu.Lock()
	d.server = server
	d.mu.Unlock()
	go func() { _ = server.Serve(listener) }()
}

func (d *outageDirectory) stop() {
	d.mu.Lock()
	server := d.server
	d.server = nil
	conns := make([]*websocket.Conn, 0, len(d.conns))
	for conn := range d.conns {
		conns = append(conns, conn)
	}
	d.conns = make(map[*websocket.Conn]struct{})
	d.mu.Unlock()
	for _, conn := range conns {
		conn.CloseNow()
	}
	if server != nil {
		_ = server.Close()
	}
}

func (d *outageDirectory) restart() {
	d.t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for {
		listener, err := net.Listen("tcp", d.addr)
		if err == nil {
			d.serve(listener)
			return
		}
		if time.Now().After(deadline) {
			d.t.Fatalf("restart fake directory on %s: %v", d.addr, err)
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func writeOutageJSON(conn *websocket.Conn, value any) bool {
	payload, err := json.Marshal(value)
	if err != nil {
		return false
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	return conn.Write(ctx, websocket.MessageText, payload) == nil
}

func streamRegisters(conn *websocket.Conn, out chan<- map[string]any) {
	stream := make(chan timedFrame, 32)
	go streamFrames(conn, stream)
	for frame := range stream {
		if frame.fields["type"] == "register" {
			out <- frame.fields
		}
	}
}

func waitUnreachableRegister(t *testing.T, registers <-chan map[string]any) map[string]any {
	t.Helper()
	select {
	case frame := <-registers:
		return frame
	case <-time.After(4 * time.Second):
		t.Fatal("directory did not receive register frame before timeout")
		return nil
	}
}

func offlineRotationScript(t *testing.T, dir, firstEndpoint, secondEndpoint string) (string, string, string, string) {
	t.Helper()
	counter := filepath.Join(dir, "counter")
	firstPID := filepath.Join(dir, "first.pid")
	secondPID := filepath.Join(dir, "second.pid")
	script := writeTunnelScript(t, fmt.Sprintf(`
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
	return script, counter, firstPID, secondPID
}

func TestRunSurvivesDirectoryOutageRotatesOfflineAndReregistersCurrentEndpoint(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	script, counter, firstPID, secondPID := offlineRotationScript(
		t, dir, "https://before-outage.trycloudflare.com", "https://after-outage.trycloudflare.com")
	leaseWindow := 700 * time.Millisecond
	registers := make(chan map[string]any, 8)
	directory := newOutageDirectory(t, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		rotateBy := time.Now().Add(30 * time.Second)
		if connection == 1 {
			rotateBy = time.Now().Add(leaseWindow)
		}
		if !writeOutageJSON(conn, leaseReplyAt(fmt.Sprintf("lease-%d", connection), int64(connection), rotateBy.UnixMilli())) {
			return
		}
		streamRegisters(conn, registers)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	running := startClient(t, tunnelConfig("http://"+directory.addr, port), options)

	first := waitUnreachableRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, first); endpoint != "https://before-outage.trycloudflare.com" {
		t.Fatalf("initial register endpoint = %q", endpoint)
	}
	oldPID := readPIDFile(t, firstPID)
	directory.stop()
	time.Sleep(120 * time.Millisecond)
	if !pidAlive(oldPID) {
		t.Fatal("tunnel stopped serving while directory was unreachable")
	}

	// The lease deadline passes offline: the agent must rotate on the last
	// policy without a directory session and keep the replacement queued.
	newPID := readPIDFile(t, secondPID)
	waitPIDGone(t, oldPID)
	if !pidAlive(newPID) {
		t.Fatal("offline replacement tunnel is not running")
	}

	directory.restart()
	reconnected := waitUnreachableRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, reconnected); endpoint != "https://after-outage.trycloudflare.com" {
		t.Fatalf("reconnect register endpoint = %q, want current endpoint after offline rotation", endpoint)
	}
	data, err := os.ReadFile(counter)
	if err != nil {
		t.Fatalf("read spawn counter: %v", err)
	}
	if strings.TrimSpace(string(data)) != "2" {
		t.Fatalf("tunnel spawn count after reconnect = %q, want 2", strings.TrimSpace(string(data)))
	}
	if !pidAlive(newPID) {
		t.Fatal("offline replacement tunnel did not survive reconnect")
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, newPID)
}

func TestRunQueuesOfflineEndpointChangeAndRegistersLatestOnReconnect(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	counter := filepath.Join(dir, "counter")
	trigger := filepath.Join(dir, "trigger")
	secondPID := filepath.Join(dir, "second.pid")
	script := writeTunnelScript(t, fmt.Sprintf(`
count=0
if [ -f '%s' ]; then count=$(cat '%s'); fi
count=$((count + 1))
echo "$count" > '%s'
if [ "$count" -eq 1 ]; then
  printf 'https://queued-old.trycloudflare.com\n'
  while [ ! -f '%s' ]; do sleep 0.02; done
  exit 1
fi
echo $$ > '%s'
printf 'https://queued-new.trycloudflare.com\n'
exec sleep 300
`, counter, counter, counter, trigger, secondPID))
	registers := make(chan map[string]any, 8)
	var errorMu sync.Mutex
	var tunnelErrors []string
	directory := newOutageDirectory(t, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		rotateBy := time.Now().Add(60 * time.Second)
		if !writeOutageJSON(conn, leaseReplyAt(fmt.Sprintf("lease-%d", connection), int64(connection), rotateBy.UnixMilli())) {
			return
		}
		streamRegisters(conn, registers)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	options.OnTunnelError = func(service string, err error) {
		errorMu.Lock()
		tunnelErrors = append(tunnelErrors, service+": "+err.Error())
		errorMu.Unlock()
	}
	running := startClient(t, tunnelConfig("http://"+directory.addr, port), options)

	first := waitUnreachableRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, first); endpoint != "https://queued-old.trycloudflare.com" {
		t.Fatalf("initial register endpoint = %q", endpoint)
	}
	directory.stop()
	if err := os.WriteFile(trigger, []byte("go\n"), 0o600); err != nil {
		t.Fatalf("write tunnel trigger: %v", err)
	}
	newPID := readPIDFile(t, secondPID)
	time.Sleep(100 * time.Millisecond)

	directory.restart()
	reconnected := waitUnreachableRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, reconnected); endpoint != "https://queued-new.trycloudflare.com" {
		t.Fatalf("reconnect register endpoint = %q, want queued latest endpoint", endpoint)
	}
	errorMu.Lock()
	errorsCopy := append([]string(nil), tunnelErrors...)
	errorMu.Unlock()
	for _, message := range errorsCopy {
		if strings.Contains(message, "no active agent session") {
			t.Fatalf("offline endpoint change was reported as an error instead of queued: %s", message)
		}
	}
	if !pidAlive(newPID) {
		t.Fatal("restarted tunnel is not alive across reconnect")
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, newPID)
}

func TestRunCapsReconnectBackoffAcrossLongOutageAndRecovers(t *testing.T) {
	port := startUpstream(t)
	dir := t.TempDir()
	script, _, firstPID, _ := offlineRotationScript(
		t, dir, "https://long-outage.trycloudflare.com", "https://unused-long-outage.trycloudflare.com")
	registers := make(chan map[string]any, 8)
	directory := newOutageDirectory(t, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifestForPort(t, readManifest(t, conn), port)
		if !writeOutageJSON(conn, leaseReplyAt(fmt.Sprintf("lease-%d", connection), int64(connection), time.Now().Add(60*time.Second).UnixMilli())) {
			return
		}
		streamRegisters(conn, registers)
	})
	options := fastOptions(nil)
	options.Tunnel = tunnelOptions(script)
	options.Backoff = client.Backoff{Initial: 5 * time.Millisecond, Max: 25 * time.Millisecond, Multiplier: 2, Jitter: 0}
	var attemptsMu sync.Mutex
	var attempts []int
	var delays []time.Duration
	options.OnRetry = func(attempt int, delay time.Duration, err error) {
		attemptsMu.Lock()
		attempts = append(attempts, attempt)
		delays = append(delays, delay)
		attemptsMu.Unlock()
	}
	running := startClient(t, tunnelConfig("http://"+directory.addr, port), options)

	first := waitUnreachableRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, first); endpoint != "https://long-outage.trycloudflare.com" {
		t.Fatalf("initial register endpoint = %q", endpoint)
	}
	pid := readPIDFile(t, firstPID)
	directory.stop()
	deadline := time.Now().Add(3 * time.Second)
	for {
		attemptsMu.Lock()
		count := len(attempts)
		attemptsMu.Unlock()
		if count >= 6 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("only %d reconnect attempts during outage, want at least 6", count)
		}
		time.Sleep(10 * time.Millisecond)
	}
	if !pidAlive(pid) {
		t.Fatal("tunnel died during long directory outage")
	}
	attemptsMu.Lock()
	maxDelay := time.Duration(0)
	for _, delay := range delays {
		if delay > maxDelay {
			maxDelay = delay
		}
	}
	attemptsMu.Unlock()
	if maxDelay > 25*time.Millisecond {
		t.Fatalf("max reconnect delay during outage = %s, want capped at 25ms", maxDelay)
	}

	directory.restart()
	reconnected := waitUnreachableRegister(t, registers)
	if endpoint := expectedRegisterEndpoint(t, reconnected); endpoint != "https://long-outage.trycloudflare.com" {
		t.Fatalf("reconnect register endpoint = %q, want live tunnel endpoint", endpoint)
	}
	if err := running.stop(t); err != context.Canceled {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	waitPIDGone(t, pid)
}

