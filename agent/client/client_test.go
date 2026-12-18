package client_test

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/client"
	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/tunnel"
	"github.com/coder/websocket"
)

const (
	testToken    = "agent-secret-token"
	testService  = "herdr"
	testPort     = 7681
	testProvider = "cloudflare-quick"
)

type handlerFunc func(request *http.Request, conn *websocket.Conn, connection int)

type testDirectory struct {
	server      *httptest.Server
	connections atomic.Int32
}

func startDirectory(t *testing.T, accept *websocket.AcceptOptions, handler handlerFunc) *testDirectory {
	t.Helper()
	return startDirectoryWith(t, httptest.NewServer, accept, handler)
}

func startDirectoryWith(
	t *testing.T,
	server func(http.Handler) *httptest.Server,
	accept *websocket.AcceptOptions,
	handler handlerFunc) *testDirectory {
	t.Helper()
	directory := &testDirectory{}
	directory.server = server(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		number := int(directory.connections.Add(1))
		conn, err := websocket.Accept(writer, request, accept)
		if err != nil {
			return
		}
		defer conn.CloseNow()
		handler(request, conn, number)
	}))
	t.Cleanup(directory.server.Close)
	return directory
}

func testConfig(directoryURL string) config.Config {
	return config.Config{
		DirectoryURL: directoryURL,
		GadgetID:     "laptop-1",
		Token:        testToken,
		Services: []config.Service{
			{Name: testService, LocalPort: testPort, Provider: testProvider},
		},
	}
}

func fastOptions(onAdmitted func(string, client.Lease)) client.Options {
	return client.Options{
		Backoff: client.Backoff{
			Initial:    5 * time.Millisecond,
			Max:        20 * time.Millisecond,
			Multiplier: 2,
			Jitter:     0.5,
		},
		DialTimeout:  time.Second,
		PingInterval: -1,
		PingTimeout:  time.Second,
		OnAdmitted:   onAdmitted,
		Random:       func() float64 { return 0.5 },
		Tunnel: tunnel.Options{
			Command: func(config.Service, string) ([]string, error) {
				return []string{"sleep", "60"}, nil
			},
		},
	}
}

type running struct {
	cancel context.CancelFunc
	result <-chan error
}

func startClient(t *testing.T, cfg config.Config, options client.Options) *running {
	t.Helper()
	instance, err := client.New(cfg, options)
	if err != nil {
		t.Fatalf("New returned error: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	result := make(chan error, 1)
	go func() {
		result <- instance.Run(ctx)
	}()
	t.Cleanup(cancel)
	return &running{cancel: cancel, result: result}
}

func (r *running) stop(t *testing.T) error {
	t.Helper()
	r.cancel()
	return waitError(t, r.result, 3*time.Second)
}

func waitError(t *testing.T, result <-chan error, timeout time.Duration) error {
	t.Helper()
	select {
	case err := <-result:
		return err
	case <-time.After(timeout):
		t.Fatal("client did not stop before timeout")
		return nil
	}
}

func readManifest(t *testing.T, conn *websocket.Conn) map[string]any {
	t.Helper()
	ctx, cancel := serverContext()
	defer cancel()
	messageType, payload, err := conn.Read(ctx)
	if err != nil {
		t.Errorf("server read manifest failed: %v", err)
		return nil
	}
	if messageType != websocket.MessageText {
		t.Errorf("manifest message type = %v, want text", messageType)
		return nil
	}
	var fields map[string]any
	if err := json.Unmarshal(payload, &fields); err != nil {
		t.Errorf("manifest is not JSON: %v; payload=%q", err, payload)
		return nil
	}
	return fields
}

func writeJSON(t *testing.T, conn *websocket.Conn, value any) {
	t.Helper()
	ctx, cancel := serverContext()
	defer cancel()
	payload, err := json.Marshal(value)
	if err != nil {
		t.Errorf("marshal server frame: %v", err)
		return
	}
	if err := conn.Write(ctx, websocket.MessageText, payload); err != nil {
		t.Errorf("server write failed: %v", err)
	}
}

func writeText(t *testing.T, conn *websocket.Conn, text string) {
	t.Helper()
	ctx, cancel := serverContext()
	defer cancel()
	if err := conn.Write(ctx, websocket.MessageText, []byte(text)); err != nil {
		t.Errorf("server write failed: %v", err)
	}
}

func serverContext() (context.Context, context.CancelFunc) {
	return context.WithTimeout(context.Background(), 5*time.Second)
}

func drainUntilClosed(conn *websocket.Conn) {
	ctx, cancel := serverContext()
	defer cancel()
	for {
		if _, _, err := conn.Read(ctx); err != nil {
			return
		}
	}
}

func holdConnection(conn *websocket.Conn) {
	drainUntilClosed(conn)
}

func leaseReply(leaseID string, generation int64) map[string]any {
	return map[string]any{
		"admitted": true,
		"lease": map[string]any{
			"leaseId":    leaseID,
			"generation": generation,
			"rotateBy":   int64(1_700_000_900_000),
		},
	}
}

func assertManifest(t *testing.T, fields map[string]any) {
	t.Helper()
	assertManifestForPort(t, fields, testPort)
}

func assertManifestForPort(t *testing.T, fields map[string]any, port int) {
	t.Helper()
	if fields == nil {
		return
	}
	if len(fields) != 6 {
		t.Errorf("manifest has %d fields (%v), want exactly type, service, tunnelOwner, prefer, constraints, upstream", len(fields), fields)
	}
	if fields["type"] != "manifest" {
		t.Errorf("manifest type = %v, want manifest", fields["type"])
	}
	if fields["service"] != testService {
		t.Errorf("manifest service = %v, want %s", fields["service"], testService)
	}
	if fields["tunnelOwner"] != "supervised" {
		t.Errorf("manifest tunnelOwner = %v, want supervised", fields["tunnelOwner"])
	}
	prefer, ok := fields["prefer"].([]any)
	if !ok || len(prefer) != 1 || prefer[0] != testProvider {
		t.Errorf("manifest prefer = %v, want [%s]", fields["prefer"], testProvider)
	}
	constraints, ok := fields["constraints"].(map[string]any)
	if !ok || len(constraints) != 0 {
		t.Errorf("manifest constraints = %v, want empty object", fields["constraints"])
	}
	wantUpstream := fmt.Sprintf("http://127.0.0.1:%d", port)
	if fields["upstream"] != wantUpstream {
		t.Errorf("manifest upstream = %v, want %s", fields["upstream"], wantUpstream)
	}
}

func TestRunConnectsAdmitsManifestAndLease(t *testing.T) {
	admitted := make(chan client.Lease, 1)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		if request.URL.Path != "/_agent" {
			t.Errorf("request path = %q, want /_agent", request.URL.Path)
		}
		if got := request.Header.Get("Authorization"); got != "Bearer "+testToken {
			t.Errorf("Authorization = %q, want bearer token", got)
		}
		assertManifest(t, readManifest(t, conn))
		writeJSON(t, conn, leaseReply("lease-1", 7))
		holdConnection(conn)
	})

	running := startClient(t, testConfig(directory.server.URL), fastOptions(func(_ string, lease client.Lease) {
		admitted <- lease
	}))
	select {
	case lease := <-admitted:
		if lease.LeaseID != "lease-1" || lease.Generation != 7 || lease.RotateBy != 1_700_000_900_000 {
			t.Fatalf("lease = %+v, want lease-1/7/1700000900000", lease)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("client did not admit before timeout")
	}
	if err := running.stop(t); !errors.Is(err, context.Canceled) {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	if got := directory.connections.Load(); got != 1 {
		t.Fatalf("connections = %d, want 1", got)
	}
}

func TestRunConnectsOverWSS(t *testing.T) {
	admitted := make(chan struct{}, 1)
	var directory *testDirectory
	directory = startDirectoryWith(t, httptest.NewTLSServer, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifest(t, readManifest(t, conn))
		writeJSON(t, conn, leaseReply("lease-tls", 1))
		admitted <- struct{}{}
		holdConnection(conn)
	})
	options := fastOptions(func(_ string, _ client.Lease) {})
	options.HTTPClient = directory.server.Client()
	running := startClient(t, testConfig(directory.server.URL), options)
	select {
	case <-admitted:
	case <-time.After(2 * time.Second):
		t.Fatal("client did not admit over wss before timeout")
	}
	if err := running.stop(t); !errors.Is(err, context.Canceled) {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}

func TestRunStopsOnPolicyClose1008(t *testing.T) {
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		readManifest(t, conn)
		if err := conn.Close(websocket.StatusPolicyViolation, "unknown gadget"); err != nil {
			t.Errorf("server close failed: %v", err)
		}
	})
	running := startClient(t, testConfig(directory.server.URL), fastOptions(nil))

	err := waitError(t, running.result, 2*time.Second)
	var closeErr *client.CloseError
	if !errors.As(err, &closeErr) {
		t.Fatalf("Run error = %v (%T), want *client.CloseError", err, err)
	}
	if closeErr.Code != 1008 {
		t.Fatalf("close code = %d, want 1008", closeErr.Code)
	}
	if !strings.Contains(closeErr.Reason, "unknown gadget") {
		t.Errorf("close reason = %q, want unknown gadget", closeErr.Reason)
	}
	time.Sleep(50 * time.Millisecond)
	if got := directory.connections.Load(); got != 1 {
		t.Fatalf("connections after 1008 = %d, want 1 (no retry storm)", got)
	}
}

func TestRunStopsOnImmediatePolicyClose1008(t *testing.T) {
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		_ = conn.Close(websocket.StatusPolicyViolation, "unknown gadget")
	})
	running := startClient(t, testConfig(directory.server.URL), fastOptions(nil))

	err := waitError(t, running.result, 2*time.Second)
	var closeErr *client.CloseError
	if !errors.As(err, &closeErr) || closeErr.Code != 1008 {
		t.Fatalf("Run error = %v (%T), want *client.CloseError 1008", err, err)
	}
	time.Sleep(50 * time.Millisecond)
	if got := directory.connections.Load(); got != 1 {
		t.Fatalf("connections after immediate 1008 = %d, want 1", got)
	}
}

func TestRunStopsOnErrorFrame(t *testing.T) {
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		readManifest(t, conn)
		writeJSON(t, conn, map[string]any{
			"type":   "error",
			"code":   "bad_request",
			"reason": "unknown message type",
		})
		holdConnection(conn)
	})
	running := startClient(t, testConfig(directory.server.URL), fastOptions(nil))

	err := waitError(t, running.result, 2*time.Second)
	var serverErr *client.ServerError
	if !errors.As(err, &serverErr) {
		t.Fatalf("Run error = %v (%T), want *client.ServerError", err, err)
	}
	if serverErr.Code != "bad_request" || !strings.Contains(serverErr.Reason, "unknown message type") {
		t.Fatalf("server error = %+v, want bad_request/unknown message type", serverErr)
	}
	time.Sleep(50 * time.Millisecond)
	if got := directory.connections.Load(); got != 1 {
		t.Fatalf("connections after error frame = %d, want 1", got)
	}
}

func TestRunErrorsOnMalformedFrame(t *testing.T) {
	malformedReplies := map[string]string{
		"invalid json":            "not json",
		"admitted wrong type":     `{"admitted":"yes"}`,
		"missing lease":           `{"admitted":true}`,
		"blank lease id":          `{"admitted":true,"lease":{"leaseId":"","generation":1,"rotateBy":1}}`,
		"zero generation":         `{"admitted":true,"lease":{"leaseId":"lease","generation":0,"rotateBy":1}}`,
		"negative rotateBy":       `{"admitted":true,"lease":{"leaseId":"lease","generation":1,"rotateBy":-1}}`,
		"unknown admission field": `{"admitted":true,"lease":{"leaseId":"lease","generation":1,"rotateBy":1},"extra":true}`,
		"missing refusal reason":  `{"admitted":false}`,
		"unknown message type":    `{"type":"mystery"}`,
	}
	for name, payload := range malformedReplies {
		t.Run(name, func(t *testing.T) {
			directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
				readManifest(t, conn)
				writeText(t, conn, payload)
				holdConnection(conn)
			})
			running := startClient(t, testConfig(directory.server.URL), fastOptions(nil))
			err := waitError(t, running.result, 2*time.Second)
			var protocolErr *client.ProtocolError
			if !errors.As(err, &protocolErr) {
				t.Fatalf("Run error = %v (%T), want *client.ProtocolError", err, err)
			}
			time.Sleep(20 * time.Millisecond)
			if got := directory.connections.Load(); got != 1 {
				t.Fatalf("connections after malformed frame = %d, want 1", got)
			}
		})
	}
}

func TestRunStopsOnMalformedPostAdmissionFrame(t *testing.T) {
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		readManifest(t, conn)
		writeJSON(t, conn, leaseReply("lease-1", 1))
		writeText(t, conn, `{"type":"unexpected"}`)
		holdConnection(conn)
	})
	admitted := make(chan struct{}, 1)
	running := startClient(t, testConfig(directory.server.URL), fastOptions(func(string, client.Lease) {
		admitted <- struct{}{}
	}))
	select {
	case <-admitted:
	case <-time.After(2 * time.Second):
		t.Fatal("client did not admit before timeout")
	}
	err := waitError(t, running.result, 2*time.Second)
	var protocolErr *client.ProtocolError
	if !errors.As(err, &protocolErr) {
		t.Fatalf("Run error = %v (%T), want *client.ProtocolError", err, err)
	}
	time.Sleep(20 * time.Millisecond)
	if got := directory.connections.Load(); got != 1 {
		t.Fatalf("connections after post-admission malformed frame = %d, want 1", got)
	}
}

func TestRunStopsOnAdmissionRefusal(t *testing.T) {
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		readManifest(t, conn)
		writeJSON(t, conn, map[string]any{
			"admitted": false,
			"reason":   "phone-managed tunnel requires phone-local upstream",
		})
		holdConnection(conn)
	})
	running := startClient(t, testConfig(directory.server.URL), fastOptions(nil))

	err := waitError(t, running.result, 2*time.Second)
	var admissionErr *client.AdmissionError
	if !errors.As(err, &admissionErr) {
		t.Fatalf("Run error = %v (%T), want *client.AdmissionError", err, err)
	}
	if admissionErr.Service != testService || !strings.Contains(admissionErr.Reason, "phone-local upstream") {
		t.Fatalf("admission error = %+v", admissionErr)
	}
	time.Sleep(20 * time.Millisecond)
	if got := directory.connections.Load(); got != 1 {
		t.Fatalf("connections after refusal = %d, want 1", got)
	}
}

func TestRunStopsOnUnauthorizedHandshake(t *testing.T) {
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		requests.Add(1)
		writer.Header().Set("WWW-Authenticate", "Bearer")
		http.Error(writer, "unauthorized", http.StatusUnauthorized)
	}))
	t.Cleanup(server.Close)
	running := startClient(t, testConfig(server.URL), fastOptions(nil))

	err := waitError(t, running.result, 2*time.Second)
	var handshakeErr *client.HandshakeError
	if !errors.As(err, &handshakeErr) {
		t.Fatalf("Run error = %v (%T), want *client.HandshakeError", err, err)
	}
	if handshakeErr.StatusCode != http.StatusUnauthorized {
		t.Fatalf("handshake status = %d, want 401", handshakeErr.StatusCode)
	}
	time.Sleep(50 * time.Millisecond)
	if got := requests.Load(); got != 1 {
		t.Fatalf("requests after 401 = %d, want 1 (no retry storm)", got)
	}
}

func TestRunReconnectsAfterDrop(t *testing.T) {
	firstAdmitted := make(chan struct{})
	var once sync.Once
	admissions := make(chan client.Lease, 2)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		assertManifest(t, readManifest(t, conn))
		writeJSON(t, conn, leaseReply(fmt.Sprintf("lease-%d", connection), int64(connection)))
		if connection == 1 {
			<-firstAdmitted
			conn.CloseNow()
			return
		}
		holdConnection(conn)
	})
	options := fastOptions(func(_ string, lease client.Lease) {
		admissions <- lease
		once.Do(func() { close(firstAdmitted) })
	})
	running := startClient(t, testConfig(directory.server.URL), options)

	var leases []client.Lease
	deadline := time.After(3 * time.Second)
	for len(leases) < 2 {
		select {
		case lease := <-admissions:
			leases = append(leases, lease)
		case <-deadline:
			t.Fatalf("received %d admissions before timeout, want 2", len(leases))
		}
	}
	if leases[0].LeaseID != "lease-1" || leases[1].LeaseID != "lease-2" {
		t.Fatalf("leases = %+v, want lease-1 then lease-2", leases)
	}
	if err := running.stop(t); !errors.Is(err, context.Canceled) {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	if got := directory.connections.Load(); got != 2 {
		t.Fatalf("connections = %d, want 2", got)
	}
}

func TestRunCancellationStopsHandshake(t *testing.T) {
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		readManifest(t, conn)
		holdConnection(conn)
	})
	admitted := make(chan struct{}, 1)
	running := startClient(t, testConfig(directory.server.URL), fastOptions(func(string, client.Lease) {
		admitted <- struct{}{}
	}))
	time.Sleep(30 * time.Millisecond)
	started := time.Now()
	if err := running.stop(t); !errors.Is(err, context.Canceled) {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	if elapsed := time.Since(started); elapsed > time.Second {
		t.Fatalf("cancellation took %v, want prompt stop", elapsed)
	}
	select {
	case <-admitted:
		t.Fatal("client admitted despite missing admission reply")
	default:
	}
	time.Sleep(20 * time.Millisecond)
	if got := directory.connections.Load(); got != 1 {
		t.Fatalf("connections after cancellation = %d, want 1", got)
	}
}

func TestRunCancelStopsBackoffWait(t *testing.T) {
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		requests.Add(1)
		http.Error(writer, "unavailable", http.StatusServiceUnavailable)
	}))
	t.Cleanup(server.Close)
	retries := make(chan struct{}, 1)
	options := fastOptions(nil)
	options.Backoff = client.Backoff{Initial: 10 * time.Second, Max: 10 * time.Second, Multiplier: 2, Jitter: 0}
	options.OnRetry = func(attempt int, delay time.Duration, err error) {
		if attempt == 1 && delay == 10*time.Second && strings.Contains(err.Error(), "503") {
			select {
			case retries <- struct{}{}:
			default:
			}
		}
	}
	running := startClient(t, testConfig(server.URL), options)
	select {
	case <-retries:
	case <-time.After(2 * time.Second):
		t.Fatal("client did not schedule retry after 503")
	}
	started := time.Now()
	if err := running.stop(t); !errors.Is(err, context.Canceled) {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	if elapsed := time.Since(started); elapsed > time.Second {
		t.Fatalf("cancellation during backoff took %v, want prompt stop", elapsed)
	}
	if got := requests.Load(); got != 1 {
		t.Fatalf("requests = %d, want 1 while waiting in backoff", got)
	}
}

func TestRunAnswersServerPing(t *testing.T) {
	pingResult := make(chan error, 1)
	admitted := make(chan struct{}, 1)
	directory := startDirectory(t, nil, func(request *http.Request, conn *websocket.Conn, connection int) {
		readManifest(t, conn)
		writeJSON(t, conn, leaseReply("lease-1", 1))
		admitted <- struct{}{}
		readerDone := make(chan struct{})
		go func() {
			defer close(readerDone)
			drainUntilClosed(conn)
		}()
		ctx, cancel := serverContext()
		defer cancel()
		pingResult <- conn.Ping(ctx)
		<-readerDone
	})
	running := startClient(t, testConfig(directory.server.URL), fastOptions(nil))
	select {
	case <-admitted:
	case <-time.After(2 * time.Second):
		t.Fatal("client did not admit before timeout")
	}
	select {
	case err := <-pingResult:
		if err != nil {
			t.Fatalf("server ping failed: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("server ping did not complete; client did not answer pong")
	}
	if err := running.stop(t); !errors.Is(err, context.Canceled) {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
}

func TestRunSendsClientPings(t *testing.T) {
	pings := make(chan struct{}, 1)
	accept := &websocket.AcceptOptions{
		OnPingReceived: func(_ context.Context, _ []byte) bool {
			select {
			case pings <- struct{}{}:
			default:
			}
			return true
		},
	}
	admitted := make(chan struct{}, 1)
	directory := startDirectory(t, accept, func(request *http.Request, conn *websocket.Conn, connection int) {
		readManifest(t, conn)
		writeJSON(t, conn, leaseReply("lease-1", 1))
		admitted <- struct{}{}
		holdConnection(conn)
	})
	options := fastOptions(nil)
	options.PingInterval = 20 * time.Millisecond
	options.PingTimeout = 200 * time.Millisecond
	running := startClient(t, testConfig(directory.server.URL), options)
	select {
	case <-admitted:
	case <-time.After(2 * time.Second):
		t.Fatal("client did not admit before timeout")
	}
	select {
	case <-pings:
	case <-time.After(2 * time.Second):
		t.Fatal("server did not receive client ping")
	}
	if err := running.stop(t); !errors.Is(err, context.Canceled) {
		t.Fatalf("Run error = %v, want context.Canceled", err)
	}
	if got := directory.connections.Load(); got != 1 {
		t.Fatalf("connections = %d, want 1 while pinging", got)
	}
}

func TestBackoffDelayGrowthCapAndJitter(t *testing.T) {
	backoff := client.Backoff{
		Initial:    time.Second,
		Max:        8 * time.Second,
		Multiplier: 2,
		Jitter:     0.5,
	}
	if got := backoff.Delay(1, 0); got != 500*time.Millisecond {
		t.Errorf("attempt 1 low jitter = %v, want 500ms", got)
	}
	if got := backoff.Delay(1, 1); got != time.Second {
		t.Errorf("attempt 1 high jitter = %v, want 1s", got)
	}
	if got := backoff.Delay(2, 0.5); got != 1500*time.Millisecond {
		t.Errorf("attempt 2 mid jitter = %v, want 1.5s", got)
	}
	if got := backoff.Delay(3, 1); got != 4*time.Second {
		t.Errorf("attempt 3 high jitter = %v, want 4s", got)
	}
	if got := backoff.Delay(5, 0); got != 4*time.Second {
		t.Errorf("attempt 5 low jitter at cap = %v, want 4s", got)
	}
	if got := backoff.Delay(5, 1); got != 8*time.Second {
		t.Errorf("attempt 5 high jitter at cap = %v, want 8s", got)
	}
	if got := backoff.Delay(0, 1); got != time.Second {
		t.Errorf("attempt 0 = %v, want attempt 1 delay 1s", got)
	}
}

func TestNewRejectsInvalidBoundaryInput(t *testing.T) {
	valid := testConfig("https://router.example.test")
	cases := map[string]func(*config.Config){
		"public plain ws":   func(cfg *config.Config) { cfg.DirectoryURL = "http://router.example.test" },
		"empty token":       func(cfg *config.Config) { cfg.Token = "" },
		"missing services":  func(cfg *config.Config) { cfg.Services = nil },
		"invalid service":   func(cfg *config.Config) { cfg.Services[0].Provider = "auto" },
		"invalid directory": func(cfg *config.Config) { cfg.DirectoryURL = "ftp://router.example.test" },
	}
	for name, mutate := range cases {
		t.Run(name, func(t *testing.T) {
			cfg := valid
			cfg.Services = append([]config.Service(nil), valid.Services...)
			mutate(&cfg)
			if _, err := client.New(cfg, client.Options{}); err == nil {
				t.Fatal("New unexpectedly accepted invalid config")
			}
		})
	}
	for _, directoryURL := range []string{"http://127.0.0.1:8787", "http://localhost:8787", "http://192.168.1.20:8787", "https://router.example.test"} {
		if _, err := client.New(testConfig(directoryURL), client.Options{}); err != nil {
			t.Errorf("New rejected allowed directory %q: %v", directoryURL, err)
		}
	}
	badBackoff := fastOptions(nil)
	badBackoff.Backoff = client.Backoff{Initial: time.Second, Max: -time.Second, Multiplier: 2, Jitter: 0.5}
	if _, err := client.New(valid, badBackoff); err == nil {
		t.Error("New accepted invalid backoff")
	}
}
