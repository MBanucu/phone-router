package localproxy

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"errors"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/resolve"
)

type lookupCall struct {
	service string
}

type fakeResolver struct {
	mutex        sync.Mutex
	lookups      map[string]resolve.Lookup
	err          error
	calls        []lookupCall
	started      chan string
	release      chan struct{}
	blockService string
}

func (r *fakeResolver) LookupContext(ctx context.Context, service string) (resolve.Lookup, error) {
	r.mutex.Lock()
	r.calls = append(r.calls, lookupCall{service: service})
	started := r.started
	release := r.release
	blockService := r.blockService
	lookup := r.lookups[service]
	err := r.err
	r.mutex.Unlock()
	if started != nil {
		started <- service
	}
	if release != nil && (blockService == "" || blockService == service) {
		select {
		case <-release:
		case <-ctx.Done():
			return resolve.Lookup{}, ctx.Err()
		}
	}
	if err != nil {
		return resolve.Lookup{}, err
	}
	if lookup.Service == "" {
		return resolve.Lookup{}, resolve.ErrNotFound
	}
	return lookup, nil
}

func (r *fakeResolver) callServices() []string {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	services := make([]string, 0, len(r.calls))
	for _, call := range r.calls {
		services = append(services, call.service)
	}
	return services
}

func healthyLookup(service, endpoint string) resolve.Lookup {
	now := time.Now()
	return resolve.Lookup{
		Service:    service,
		Provider:   "cloudflare-quick",
		Endpoint:   endpoint,
		Generation: 1,
		IssuedAt:   now.UnixMilli(),
		ExpiresAt:  now.Add(time.Hour).UnixMilli(),
		Health:     "healthy",
		Candidates: []resolve.Candidate{},
	}
}

func startServer(t *testing.T, config Config) (*Server, string) {
	t.Helper()
	if config.ListenAddr == "" {
		config.ListenAddr = "127.0.0.1:0"
	}
	server, err := NewServer(config)
	if err != nil {
		t.Fatalf("NewServer returned error: %v", err)
	}
	listener, err := server.Listen()
	if err != nil {
		t.Fatalf("Listen returned error: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() {
		done <- server.Serve(ctx, listener)
	}()
	t.Cleanup(func() {
		cancel()
		listener.Close()
		select {
		case err := <-done:
			if err != nil && !errors.Is(err, context.Canceled) {
				t.Errorf("Serve returned error: %v", err)
			}
		case <-time.After(2 * time.Second):
			t.Error("Serve did not stop after cleanup cancellation")
		}
	})
	return server, listener.Addr().String()
}

func proxyHTTPClient(proxyAddress string) *http.Client {
	return &http.Client{
		Timeout: 5 * time.Second,
		Transport: &http.Transport{
			Proxy:             nil,
			DisableKeepAlives: true,
			DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
				return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, network, proxyAddress)
			},
		},
	}
}

func TestHTTPHostRoutesToEndpointLeaseAndPreservesRequest(t *testing.T) {
	var gotHost string
	var gotPath string
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		gotHost = request.Host
		gotPath = request.URL.Path
		writer.Header().Set("X-Origin", "upstream")
		io.WriteString(writer, "hello from origin")
	}))
	t.Cleanup(upstream.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", upstream.URL),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
	})
	request, err := http.NewRequest(http.MethodGet, "http://herdr.dir/api/v1?answer=42", nil)
	if err != nil {
		t.Fatalf("build request: %v", err)
	}
	response, err := proxyHTTPClient(proxyAddress).Do(request)
	if err != nil {
		t.Fatalf("request through proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "hello from origin" {
		t.Fatalf("body = %q, want origin body", body)
	}
	if response.Header.Get("X-Origin") != "upstream" {
		t.Fatalf("X-Origin = %q, want upstream", response.Header.Get("X-Origin"))
	}
	if gotHost != "herdr.dir" {
		t.Errorf("upstream Host = %q, want preserved directory name", gotHost)
	}
	if gotPath != "/api/v1" {
		t.Errorf("upstream path = %q, want /api/v1", gotPath)
	}
	if services := resolver.callServices(); len(services) != 1 || services[0] != "herdr.dir" {
		t.Errorf("resolver calls = %v, want [herdr]", services)
	}
}

func TestHTTPHostNormalizesCasePortAndTrailingDot(t *testing.T) {
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		io.WriteString(writer, "ok")
	}))
	t.Cleanup(upstream.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", upstream.URL),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
	})
	connection, err := net.DialTimeout("tcp", proxyAddress, 2*time.Second)
	if err != nil {
		t.Fatalf("dial proxy: %v", err)
	}
	defer connection.Close()
	io.WriteString(connection, "GET / HTTP/1.1\r\nHost: HERDR.DIR.:8080\r\nConnection: close\r\n\r\n")
	response, err := io.ReadAll(connection)
	if err != nil {
		t.Fatalf("read proxy response: %v", err)
	}
	if !strings.Contains(string(response), "ok") {
		t.Fatalf("response = %q, want ok", response)
	}
	if services := resolver.callServices(); len(services) != 1 || services[0] != "herdr.dir" {
		t.Errorf("resolver calls = %v, want [herdr]", services)
	}
}

func TestTLSSNIRoutesRawPassthroughToEndpointLease(t *testing.T) {
	certificate, roots := testCertificate(t, []string{"herdr.dir", "127.0.0.1"})
	var gotSNI string
	upstreamListener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen upstream: %v", err)
	}
	t.Cleanup(func() { upstreamListener.Close() })
	tlsListener := tls.NewListener(upstreamListener, &tls.Config{
		MinVersion: tls.VersionTLS12,
		GetCertificate: func(hello *tls.ClientHelloInfo) (*tls.Certificate, error) {
			gotSNI = hello.ServerName
			return &certificate, nil
		},
	})
	go func() {
		for {
			connection, err := tlsListener.Accept()
			if err != nil {
				return
			}
			request := make([]byte, 0, 512)
			buffer := make([]byte, 512)
			for !strings.Contains(string(request), "\r\n\r\n") {
				count, err := connection.Read(buffer)
				if count > 0 {
					request = append(request, buffer[:count]...)
				}
				if err != nil {
					break
				}
			}
			if strings.Contains(string(request), "\r\n\r\n") {
				io.WriteString(connection, "HTTP/1.1 200 OK\r\nContent-Length: 9\r\nConnection: close\r\n\r\nsni-origin")
			}
			connection.Close()
		}
	}()
	endpoint := "https://" + upstreamListener.Addr().String()
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", endpoint),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
		RootCAs:  roots,
	})
	host, port, err := net.SplitHostPort(proxyAddress)
	if err != nil {
		t.Fatalf("split proxy address: %v", err)
	}
	connection, err := tls.Dial("tcp", net.JoinHostPort(host, port), &tls.Config{
		MinVersion: tls.VersionTLS12,
		ServerName: "herdr.dir",
		RootCAs:    roots,
	})
	if err != nil {
		t.Fatalf("TLS dial proxy: %v", err)
	}
	defer connection.Close()
	io.WriteString(connection, "GET / HTTP/1.1\r\nHost: herdr.dir\r\nConnection: close\r\n\r\n")
	response, err := io.ReadAll(connection)
	if err != nil {
		t.Fatalf("read TLS response: %v", err)
	}
	if !strings.Contains(string(response), "sni-origin") {
		t.Fatalf("response = %q, want sni-origin", response)
	}
	if gotSNI != "herdr.dir" {
		t.Errorf("upstream SNI = %q, want herdr.dir raw passthrough", gotSNI)
	}
	if services := resolver.callServices(); len(services) != 1 || services[0] != "herdr.dir" {
		t.Errorf("resolver calls = %v, want [herdr]", services)
	}
}

func TestHTTPSDNSEndpointWrapsTLSForPlainHTTPClient(t *testing.T) {
	upstream := httptest.NewTLSServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Host != "herdr.dir" {
			http.Error(writer, "wrong host", http.StatusBadRequest)
			return
		}
		io.WriteString(writer, "tls-origin")
	}))
	t.Cleanup(upstream.Close)
	roots := x509.NewCertPool()
	roots.AddCert(upstream.Certificate())
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", upstream.URL),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
		RootCAs:  roots,
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/secure")
	if err != nil {
		t.Fatalf("request through proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "tls-origin" {
		t.Fatalf("body = %q, want tls-origin", body)
	}
}

func TestRejectsUnknownHostWithoutResolvingOrDialing(t *testing.T) {
	var upstreamHits atomic.Int64
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		upstreamHits.Add(1)
	}))
	t.Cleanup(upstream.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", upstream.URL),
		"other":     healthyLookup("other", upstream.URL),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
	})
	cases := []string{
		"GET / HTTP/1.1\r\nHost: unknown.dir\r\nConnection: close\r\n\r\n",
		"GET / HTTP/1.1\r\nHost: other.dir\r\nConnection: close\r\n\r\n",
		"GET / HTTP/1.1\r\nHost: herdr.other\r\nConnection: close\r\n\r\n",
		"GET / HTTP/1.1\r\n\r\n",
		"CONNECT herdr.dir:443 HTTP/1.1\r\nHost: herdr.dir\r\n\r\n",
		"GET / HTTP/1.1\r\nHost: herdr.dir\r\nHost: other.dir\r\n\r\n",
	}
	for _, request := range cases {
		connection, err := net.DialTimeout("tcp", proxyAddress, 2*time.Second)
		if err != nil {
			t.Fatalf("dial proxy: %v", err)
		}
		io.WriteString(connection, request)
		connection.SetReadDeadline(time.Now().Add(2 * time.Second))
		buffer := make([]byte, 64)
		if _, err := connection.Read(buffer); err == nil {
			t.Errorf("request %q was not closed fail-closed", request)
		}
		connection.Close()
	}
	if calls := resolver.callServices(); len(calls) != 0 {
		t.Errorf("resolver calls = %v, want none for rejected hosts", calls)
	}
	if upstreamHits.Load() != 0 {
		t.Errorf("upstream hits = %d, want 0", upstreamHits.Load())
	}
}

func TestMalformedTLSAndExpiredEndpointFailClosed(t *testing.T) {
	var upstreamHits atomic.Int64
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		upstreamHits.Add(1)
	}))
	t.Cleanup(upstream.Close)
	expired := healthyLookup("herdr", upstream.URL)
	expired.ExpiresAt = time.Now().Add(-time.Minute).UnixMilli()
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr": expired,
	}}
	_, proxyAddress := startServer(t, Config{
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
	})
	connection, err := net.DialTimeout("tcp", proxyAddress, 2*time.Second)
	if err != nil {
		t.Fatalf("dial proxy: %v", err)
	}
	io.WriteString(connection, "\x16\x03\x01\x00\x05\x01\x00\x00\x01\x00")
	connection.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := io.ReadAll(connection); err != nil {
		t.Fatalf("read malformed TLS response: %v", err)
	}
	connection.Close()
	connection, err = net.DialTimeout("tcp", proxyAddress, 2*time.Second)
	if err != nil {
		t.Fatalf("dial proxy: %v", err)
	}
	io.WriteString(connection, "GET / HTTP/1.1\r\nHost: herdr\r\n\r\n")
	connection.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := io.ReadAll(connection); err != nil {
		t.Fatalf("read expired response: %v", err)
	}
	connection.Close()
	if upstreamHits.Load() != 0 {
		t.Errorf("upstream hits = %d, want 0", upstreamHits.Load())
	}
	if calls := resolver.callServices(); len(calls) != 1 || calls[0] != "herdr" {
		t.Errorf("resolver calls = %v, want one lookup for expired endpoint", calls)
	}
}

func TestSlowLookupDoesNotBlockOtherClients(t *testing.T) {
	firstUpstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		io.WriteString(writer, "slow")
	}))
	t.Cleanup(firstUpstream.Close)
	secondUpstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		io.WriteString(writer, "fast")
	}))
	t.Cleanup(secondUpstream.Close)
	started := make(chan string, 2)
	release := make(chan struct{})
	resolver := &fakeResolver{
		lookups: map[string]resolve.Lookup{
			"slow": healthyLookup("slow", firstUpstream.URL),
			"fast": healthyLookup("fast", secondUpstream.URL),
		},
		started:      started,
		release:      release,
		blockService: "slow",
	}
	_, proxyAddress := startServer(t, Config{
		Services: map[string]bool{"slow": true, "fast": true},
		Resolver: resolver,
	})
	slowDone := make(chan error, 1)
	go func() {
		connection, err := net.DialTimeout("tcp", proxyAddress, 2*time.Second)
		if err != nil {
			slowDone <- err
			return
		}
		defer connection.Close()
		_, err = io.WriteString(connection, "GET / HTTP/1.1\r\nHost: slow\r\n\r\n")
		slowDone <- err
	}()
	select {
	case <-started:
	case <-time.After(2 * time.Second):
		t.Fatal("slow lookup never started")
	}
	fastDone := make(chan string, 1)
	go func() {
		response, err := proxyHTTPClient(proxyAddress).Get("http://fast/")
		if err != nil {
			fastDone <- "error: " + err.Error()
			return
		}
		defer response.Body.Close()
		body, _ := io.ReadAll(response.Body)
		fastDone <- string(body)
	}()
	select {
	case body := <-fastDone:
		if body != "fast" {
			t.Fatalf("fast response = %q, want fast", body)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("fast client was blocked by slow resolver")
	}
	close(release)
	select {
	case err := <-slowDone:
		if err != nil {
			t.Fatalf("slow write failed: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("slow client write did not finish")
	}
}

func TestServerCancellationClosesListenerAndActiveConnections(t *testing.T) {
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{}}
	server, err := NewServer(Config{
		ListenAddr:   "127.0.0.1:0",
		Services:     map[string]bool{"herdr": true},
		Resolver:     resolver,
		SniffTimeout: 2 * time.Second,
	})
	if err != nil {
		t.Fatalf("NewServer returned error: %v", err)
	}
	listener, err := server.Listen()
	if err != nil {
		t.Fatalf("Listen returned error: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() {
		done <- server.Serve(ctx, listener)
	}()
	connection, err := net.DialTimeout("tcp", listener.Addr().String(), 2*time.Second)
	if err != nil {
		t.Fatalf("dial proxy: %v", err)
	}
	defer connection.Close()
	io.WriteString(connection, "GET /")
	cancel()
	select {
	case err := <-done:
		if err != nil && !errors.Is(err, context.Canceled) {
			t.Fatalf("Serve returned error: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("Serve did not stop after cancellation")
	}
	connection.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := connection.Read(make([]byte, 1)); err == nil {
		t.Fatal("active connection was not closed on shutdown")
	}
	if _, err := net.DialTimeout("tcp", listener.Addr().String(), 200*time.Millisecond); err == nil {
		t.Fatal("listener still accepted connections after shutdown")
	}
}

type sequenceResolver struct {
	mutex   sync.Mutex
	lookups map[string][]resolve.Lookup
	calls   []string
}

func (r *sequenceResolver) LookupContext(_ context.Context, service string) (resolve.Lookup, error) {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	r.calls = append(r.calls, service)
	sequence := r.lookups[service]
	if len(sequence) == 0 {
		return resolve.Lookup{}, resolve.ErrNotFound
	}
	lookup := sequence[0]
	if len(sequence) > 1 {
		r.lookups[service] = sequence[1:]
	}
	return lookup, nil
}

func (r *sequenceResolver) callCount(service string) int {
	r.mutex.Lock()
	defer r.mutex.Unlock()
	count := 0
	for _, call := range r.calls {
		if call == service {
			count++
		}
	}
	return count
}

func lookupForEndpoint(service, endpoint string, generation int64) resolve.Lookup {
	now := time.Now()
	return resolve.Lookup{
		Service:    service,
		Provider:   "cloudflare-quick",
		Endpoint:   endpoint,
		Generation: generation,
		IssuedAt:   now.UnixMilli(),
		ExpiresAt:  now.Add(time.Hour).UnixMilli(),
		Health:     "healthy",
		Candidates: []resolve.Candidate{},
	}
}

func TestFailedEndpointProbeRequestsAnotherLeaseBeforeSendingData(t *testing.T) {
	dead := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		http.Error(writer, "dead endpoint", http.StatusServiceUnavailable)
	}))
	t.Cleanup(dead.Close)
	var liveAuth []string
	var liveMethods []string
	live := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		liveAuth = append(liveAuth, request.Header.Get("Authorization"))
		liveMethods = append(liveMethods, request.Method)
		io.WriteString(writer, "second-origin")
	}))
	t.Cleanup(live.Close)
	resolver := &sequenceResolver{lookups: map[string][]resolve.Lookup{
		"herdr.dir": {
			lookupForEndpoint("herdr.dir", dead.URL, 1),
			lookupForEndpoint("herdr.dir", live.URL, 2),
		},
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/from-probe")
	if err != nil {
		t.Fatalf("request through proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "second-origin" {
		t.Fatalf("body = %q, want second-origin after failed probe repeat", body)
	}
	if calls := resolver.callCount("herdr.dir"); calls != 2 {
		t.Fatalf("resolver calls = %d, want 2 (failed probe + accepted lease)", calls)
	}
	for _, auth := range liveAuth {
		if auth != "" {
			t.Errorf("live endpoint Authorization = %q, want empty", auth)
		}
	}
	if len(liveMethods) != 2 || liveMethods[0] != http.MethodHead {
		t.Errorf("live endpoint methods = %v, want HEAD probe then data", liveMethods)
	}
}

func TestAllFailedEndpointProbesFailClosedAfterBoundedRepeats(t *testing.T) {
	var probeHits atomic.Int64
	var dataHits atomic.Int64
	dead := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Method == http.MethodHead {
			probeHits.Add(1)
		} else {
			dataHits.Add(1)
		}
		http.Error(writer, "unreachable lease", http.StatusServiceUnavailable)
	}))
	t.Cleanup(dead.Close)
	resolver := &sequenceResolver{lookups: map[string][]resolve.Lookup{
		"herdr.dir": {lookupForEndpoint("herdr.dir", dead.URL, 1)},
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/")
	if err == nil {
		response.Body.Close()
		t.Fatal("request through proxy succeeded with only dead candidates")
	}
	if calls := resolver.callCount("herdr.dir"); calls != resolve.DefaultLeaseAttempts {
		t.Fatalf("resolver calls = %d, want %d bounded repeats", calls, resolve.DefaultLeaseAttempts)
	}
	if probeHits.Load() != resolve.DefaultLeaseAttempts {
		t.Fatalf("probe hits = %d, want %d", probeHits.Load(), resolve.DefaultLeaseAttempts)
	}
	if dataHits.Load() != 0 {
		t.Fatalf("failed endpoint received %d data requests, want 0", dataHits.Load())
	}
}

func TestLocalProxyDefaultLookupBudgetFitsClientTimeout(t *testing.T) {
	if defaultLookupTimeout > 5*time.Second {
		t.Fatalf("defaultLookupTimeout = %s, want at most 5s", defaultLookupTimeout)
	}
}

func TestLocalProxyAcceptsServiceLabelOrDirectoryName(t *testing.T) {
	cases := []struct {
		name     string
		suffix   string
		services map[string]bool
	}{
		{"label", ".dir", map[string]bool{"demo": true}},
		{"directory name", ".dir", map[string]bool{"demo.dir": true}},
		{"suffix without dot", "dir", map[string]bool{"demo.dir": true}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
				io.WriteString(writer, "identity-origin")
			}))
			t.Cleanup(upstream.Close)
			resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
				"demo.dir": healthyLookup("demo.dir", upstream.URL),
			}}
			_, proxyAddress := startServer(t, Config{
				Suffix:   tc.suffix,
				Services: tc.services,
				Resolver: resolver,
			})
			response, err := proxyHTTPClient(proxyAddress).Get("http://demo.dir/identity")
			if err != nil {
				t.Fatalf("request through local proxy: %v", err)
			}
			defer response.Body.Close()
			body, err := io.ReadAll(response.Body)
			if err != nil {
				t.Fatalf("read response: %v", err)
			}
			if string(body) != "identity-origin" {
				t.Fatalf("body = %q, want identity-origin", body)
			}
			if calls := resolver.callServices(); len(calls) != 1 || calls[0] != "demo.dir" {
				t.Fatalf("resolver calls = %v, want [demo.dir]", calls)
			}
		})
	}
}

func TestNewServerValidatesConfigurationFailClosed(t *testing.T) {
	validResolver := &fakeResolver{lookups: map[string]resolve.Lookup{}}
	cases := []struct {
		name   string
		config Config
	}{
		{
			name: "non-loopback listen address",
			config: Config{
				ListenAddr: "0.0.0.0:8080",
				Services:   map[string]bool{"herdr": true},
				Resolver:   validResolver,
			},
		},
		{
			name: "missing resolver",
			config: Config{
				ListenAddr: "127.0.0.1:8080",
				Services:   map[string]bool{"herdr": true},
			},
		},
		{
			name: "missing services",
			config: Config{
				ListenAddr: "127.0.0.1:8080",
				Resolver:   validResolver,
			},
		},
		{
			name: "invalid suffix",
			config: Config{
				ListenAddr: "127.0.0.1:8080",
				Suffix:     "bad suffix",
				Services:   map[string]bool{"herdr": true},
				Resolver:   validResolver,
			},
		},
		{
			name: "negative sniff timeout",
			config: Config{
				ListenAddr:   "127.0.0.1:8080",
				Services:     map[string]bool{"herdr": true},
				Resolver:     validResolver,
				SniffTimeout: -time.Second,
			},
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if _, err := NewServer(tc.config); err == nil {
				t.Fatal("NewServer unexpectedly accepted invalid config")
			}
		})
	}
}

func testCertificate(t *testing.T, names []string) (tls.Certificate, *x509.CertPool) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate key: %v", err)
	}
	serial, err := rand.Int(rand.Reader, big.NewInt(1<<62))
	if err != nil {
		t.Fatalf("serial: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber: serial,
		Subject:      pkix.Name{CommonName: names[0]},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().Add(time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		DNSNames:     names,
	}
	for _, name := range names {
		if ip := net.ParseIP(name); ip != nil {
			template.IPAddresses = append(template.IPAddresses, ip)
		}
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create certificate: %v", err)
	}
	keyDER, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		t.Fatalf("marshal key: %v", err)
	}
	certificate, err := tls.X509KeyPair(
		pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}),
		pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: keyDER}),
	)
	if err != nil {
		t.Fatalf("load key pair: %v", err)
	}
	parsed, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatalf("parse certificate: %v", err)
	}
	roots := x509.NewCertPool()
	roots.AddCert(parsed)
	return certificate, roots
}
