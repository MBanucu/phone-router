package tunnel_test

import (
	"context"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/tunnel"
)

func writeScript(t *testing.T, body string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "fake-tunnel")
	if err := os.WriteFile(path, []byte("#!/bin/sh\n"+body), 0o755); err != nil {
		t.Fatalf("write fake tunnel script: %v", err)
	}
	return path
}

func upstreamPort(t *testing.T) int {
	t.Helper()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, "ok")
	}))
	t.Cleanup(server.Close)
	return server.Listener.Addr().(*net.TCPAddr).Port
}

func closedPort(t *testing.T) int {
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

func readPID(t *testing.T, path string) int {
	t.Helper()
	deadline := time.Now().Add(time.Second)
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

func processAlive(pid int) bool {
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

func waitProcessGone(t *testing.T, pid int) {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for processAlive(pid) {
		if time.Now().After(deadline) {
			_ = syscall.Kill(pid, syscall.SIGKILL)
			t.Fatalf("process %d is still alive", pid)
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func testOptions(script string) tunnel.Options {
	return tunnel.Options{
		Command: func(config.Service, string) ([]string, error) {
			return []string{script}, nil
		},
		StartupTimeout:    2 * time.Second,
		ProbeTimeout:      300 * time.Millisecond,
		ProbeAttempts:     1,
		ProbeRetryDelay:   10 * time.Millisecond,
		RestartInitial:    50 * time.Millisecond,
		RestartMax:        100 * time.Millisecond,
		RestartMultiplier: 2,
		RestartJitter:     0,
		Clock:             func() time.Time { return time.UnixMilli(1_700_000_000_000) },
		Random:            func() float64 { return 0.5 },
	}
}

func TestSupervisorParsesEndpointProbesUpstreamAndStopsProcessTree(t *testing.T) {
	port := upstreamPort(t)
	dir := t.TempDir()
	directPID := filepath.Join(dir, "direct.pid")
	childPID := filepath.Join(dir, "child.pid")
	script := writeScript(t, fmt.Sprintf(`
echo $$ > '%s'
sleep 300 &
echo $! > '%s'
printf 'banner line\nhttps://alpha-one.trycloudflare.com\n'
wait
`, directPID, childPID))
	service := config.Service{Name: "herdr", LocalPort: port, Provider: "cloudflare-quick"}
	endpoints := make(chan tunnel.Endpoint, 1)
	retries := make(chan error, 2)
	supervisor, err := tunnel.NewSupervisor(service, testOptions(script), tunnel.Callbacks{
		OnEndpoint: func(_ context.Context, endpoint tunnel.Endpoint) {
			endpoints <- endpoint
		},
		OnRetry: func(_ string, _ int, _ time.Duration, err error) {
			retries <- err
		},
	})
	if err != nil {
		t.Fatalf("NewSupervisor returned error: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	supervisor.Start(ctx)

	select {
	case endpoint := <-endpoints:
		if endpoint.Service != "herdr" || endpoint.Provider != "cloudflare-quick" ||
			endpoint.Address != "https://alpha-one.trycloudflare.com" {
			t.Fatalf("endpoint = %+v", endpoint)
		}
		wantExpires := time.UnixMilli(1_700_000_000_000).Add(24 * time.Hour).UnixMilli()
		if endpoint.ExpiresAt != wantExpires {
			t.Errorf("expiresAt = %d, want %d", endpoint.ExpiresAt, wantExpires)
		}
	case err := <-retries:
		t.Fatalf("supervisor retried before endpoint: %v", err)
	case <-time.After(3 * time.Second):
		t.Fatal("supervisor did not emit endpoint before timeout")
	}
	direct := readPID(t, directPID)
	child := readPID(t, childPID)
	if !processAlive(child) {
		t.Fatal("fake tunnel child process is not running")
	}

	supervisor.Stop()
	supervisor.Stop()
	waitProcessGone(t, direct)
	waitProcessGone(t, child)
}

func TestSupervisorRestartsTunnelAfterUnexpectedDeath(t *testing.T) {
	port := upstreamPort(t)
	dir := t.TempDir()
	counter := filepath.Join(dir, "counter")
	trigger := filepath.Join(dir, "trigger")
	secondPID := filepath.Join(dir, "second.pid")
	script := writeScript(t, fmt.Sprintf(`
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
`, counter, counter, counter, trigger, secondPID))
	service := config.Service{Name: "herdr", LocalPort: port, Provider: "cloudflare-quick"}
	endpoints := make(chan tunnel.Endpoint, 4)
	gone := make(chan string, 4)
	retry := make(chan struct {
		attempt int
		delay   time.Duration
	}, 1)
	supervisor, err := tunnel.NewSupervisor(service, testOptions(script), tunnel.Callbacks{
		OnEndpoint: func(_ context.Context, endpoint tunnel.Endpoint) {
			endpoints <- endpoint
		},
		OnGone: func(service string) {
			gone <- service
		},
		OnRetry: func(_ string, attempt int, delay time.Duration, _ error) {
			select {
			case retry <- struct {
				attempt int
				delay   time.Duration
			}{attempt: attempt, delay: delay}:
			default:
			}
		},
	})
	if err != nil {
		t.Fatalf("NewSupervisor returned error: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	supervisor.Start(ctx)

	first := waitEndpoint(t, endpoints)
	if first.Address != "https://one-restart.trycloudflare.com" {
		t.Fatalf("first endpoint = %+v", first)
	}
	if err := os.WriteFile(trigger, nil, 0o600); err != nil {
		t.Fatalf("write trigger: %v", err)
	}
	select {
	case service := <-gone:
		if service != "herdr" {
			t.Fatalf("OnGone service = %q", service)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("supervisor did not report endpoint gone after death")
	}
	second := waitEndpoint(t, endpoints)
	if second.Address != "https://two-restart.trycloudflare.com" {
		t.Fatalf("second endpoint = %+v", second)
	}
	select {
	case request := <-retry:
		if request.attempt != 1 || request.delay != 50*time.Millisecond {
			t.Errorf("retry request = %+v, want attempt 1 delay 50ms", request)
		}
	case <-time.After(time.Second):
		t.Fatal("supervisor did not report retry")
	}
	pid := readPID(t, secondPID)
	supervisor.Stop()
	waitProcessGone(t, pid)
}

func TestSupervisorSkipsRegistrationWhenLocalUpstreamIsUnhealthy(t *testing.T) {
	port := closedPort(t)
	pidFile := filepath.Join(t.TempDir(), "pid")
	script := writeScript(t, fmt.Sprintf(`
echo $$ > '%s'
printf 'https://unhealthy.trycloudflare.com\n'
exec sleep 300
`, pidFile))
	service := config.Service{Name: "herdr", LocalPort: port, Provider: "cloudflare-quick"}
	endpoints := make(chan tunnel.Endpoint, 1)
	retry := make(chan error, 2)
	options := testOptions(script)
	options.ProbeTimeout = 100 * time.Millisecond
	options.RestartInitial = 5 * time.Second
	options.RestartMax = 5 * time.Second
	supervisor, err := tunnel.NewSupervisor(service, options, tunnel.Callbacks{
		OnEndpoint: func(_ context.Context, endpoint tunnel.Endpoint) {
			endpoints <- endpoint
		},
		OnRetry: func(_ string, _ int, _ time.Duration, err error) {
			retry <- err
		},
	})
	if err != nil {
		t.Fatalf("NewSupervisor returned error: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	supervisor.Start(ctx)

	select {
	case err := <-retry:
		if err == nil || !strings.Contains(err.Error(), "upstream") {
			t.Fatalf("retry error = %v, want upstream health failure", err)
		}
	case endpoint := <-endpoints:
		t.Fatalf("unhealthy upstream still emitted endpoint %+v", endpoint)
	case <-time.After(2 * time.Second):
		t.Fatal("supervisor did not report unhealthy upstream")
	}
	select {
	case endpoint := <-endpoints:
		t.Fatalf("unhealthy upstream emitted endpoint %+v", endpoint)
	default:
	}
	pid := readPID(t, pidFile)
	supervisor.Stop()
	waitProcessGone(t, pid)
}

func waitEndpoint(t *testing.T, endpoints <-chan tunnel.Endpoint) tunnel.Endpoint {
	t.Helper()
	select {
	case endpoint := <-endpoints:
		return endpoint
	case <-time.After(3 * time.Second):
		t.Fatal("endpoint was not emitted before timeout")
		return tunnel.Endpoint{}
	}
}

func TestNewSupervisorRejectsUnsupportedProviderAndTestCommand(t *testing.T) {
	service := config.Service{Name: "herdr", LocalPort: 8080, Provider: "bore"}
	if _, err := tunnel.NewSupervisor(service, tunnel.Options{}, tunnel.Callbacks{}); err == nil {
		t.Fatal("NewSupervisor accepted unsupported provider")
	}
}

func TestLocalProbeHealthyStatusBelow500(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "missing", http.StatusNotFound)
	}))
	defer server.Close()
	port := server.Listener.Addr().(*net.TCPAddr).Port
	if err := tunnel.ProbeLocalUpstream(context.Background(), port, 200*time.Millisecond); err != nil {
		t.Fatalf("ProbeLocalUpstream rejected 404 upstream: %v", err)
	}
}

func TestLocalTCPProbeAcceptsSSHLikeListenerAndRejectsClosedPort(t *testing.T) {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer listener.Close()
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
	if err := tunnel.ProbeLocalTCPUpstream(context.Background(), port, 200*time.Millisecond); err != nil {
		t.Fatalf("ProbeLocalTCPUpstream rejected raw TCP listener: %v", err)
	}
	if err := tunnel.ProbeLocalTCPUpstream(context.Background(), closedPort(t), 200*time.Millisecond); err == nil {
		t.Fatal("ProbeLocalTCPUpstream accepted a closed port")
	}
}

func TestSupervisorTCPProtocolProbesTCPAndEmitsTCPEndpoint(t *testing.T) {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer listener.Close()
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
	script := writeScript(t, "printf 'tcp://ssh-termux.pinggy.link:1234\\n'\nexec sleep 300\n")
	service := config.Service{
		Name:      "ssh-termux",
		LocalPort: port,
		Provider:  "pinggy",
		Protocol:  "tcp",
	}
	endpoints := make(chan tunnel.Endpoint, 1)
	supervisor, err := tunnel.NewSupervisor(service, testOptions(script), tunnel.Callbacks{
		OnEndpoint: func(_ context.Context, endpoint tunnel.Endpoint) {
			endpoints <- endpoint
		},
	})
	if err != nil {
		t.Fatalf("NewSupervisor returned error: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	supervisor.Start(ctx)
	endpoint := waitEndpoint(t, endpoints)
	if endpoint.Address != "tcp://ssh-termux.pinggy.link:1234" {
		t.Fatalf("endpoint = %+v", endpoint)
	}
	supervisor.Stop()
}

func TestCallbacksAreOptional(t *testing.T) {
	port := upstreamPort(t)
	script := writeScript(t, "printf 'https://optional.trycloudflare.com\\n'\nexec sleep 300\n")
	service := config.Service{Name: "herdr", LocalPort: port, Provider: "cloudflare-quick"}
	var mu sync.Mutex
	supervisor, err := tunnel.NewSupervisor(service, testOptions(script), tunnel.Callbacks{})
	if err != nil {
		t.Fatalf("NewSupervisor returned error: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	supervisor.Start(ctx)
	time.Sleep(50 * time.Millisecond)
	mu.Lock()
	supervisor.Stop()
	mu.Unlock()
}
