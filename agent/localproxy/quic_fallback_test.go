package localproxy

import (
	"io"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/quicclient"
	"github.com/MBanucu/phone-router/agent/resolve"
)

// quicLookup returns a lookup for service with a QUIC candidate pointing at
// quicAddr plus a TCP endpoint for fallback.
func quicLookup(service, endpoint, quicAddr string) resolve.Lookup {
	now := time.Now()
	return resolve.Lookup{
		Service:    service,
		Provider:   "cloudflare-quick",
		Endpoint:   endpoint,
		Generation: 1,
		IssuedAt:   now.UnixMilli(),
		ExpiresAt:  now.Add(time.Hour).UnixMilli(),
		Health:     "healthy",
		Candidates: []resolve.Candidate{
			{Kind: "loopback", Address: endpoint},
			{Kind: "loopback", Address: quicAddr},
		},
	}
}

func TestHTTPHostFallsBackToTCPWhenQUICUnavailable(t *testing.T) {
	var upstreamHits int64
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		atomic.AddInt64(&upstreamHits, 1)
		io.WriteString(writer, "tcp-origin")
	}))
	t.Cleanup(upstream.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": quicLookup("herdr.dir", upstream.URL, "quic://127.0.0.1:1"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:          ".dir",
		Services:        map[string]bool{"herdr": true},
		Resolver:        resolver,
		QuicMode:        quicclient.ModeAuto,
		QuicDialTimeout: 500 * time.Millisecond,
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/x")
	if err != nil {
		t.Fatalf("request through proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "tcp-origin" {
		t.Fatalf("body = %q, want tcp-origin", body)
	}
	if upstreamHits == 0 {
		t.Fatal("TCP endpoint received no request; QUIC should fall back to TCP")
	}
}

func TestHTTPHostIgnoresQuicWhenModeOff(t *testing.T) {
	var upstreamHits int64
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		atomic.AddInt64(&upstreamHits, 1)
		io.WriteString(writer, "tcp-origin")
	}))
	t.Cleanup(upstream.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": quicLookup("herdr.dir", upstream.URL, "quic://127.0.0.1:1"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
		QuicMode: quicclient.ModeOff,
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/x")
	if err != nil {
		t.Fatalf("request through proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "tcp-origin" {
		t.Fatalf("body = %q, want tcp-origin", body)
	}
	if upstreamHits == 0 {
		t.Fatal("TCP endpoint received no request; mode off must use TCP only")
	}
}

func TestHTTPHostModeRequireFailsWithoutQuic(t *testing.T) {
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": quicLookup("herdr.dir", "http://127.0.0.1:1", "quic://127.0.0.1:1"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
		QuicMode: quicclient.ModeRequire,
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/x")
	if err == nil {
		if response != nil {
			response.Body.Close()
		}
		t.Fatal("request should fail in require mode when QUIC is unavailable")
	}
}

func TestHTTPHostWithoutQuicCandidatesUsesTCP(t *testing.T) {
	var upstreamHits int64
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		atomic.AddInt64(&upstreamHits, 1)
		io.WriteString(writer, "tcp-origin")
	}))
	t.Cleanup(upstream.Close)
	now := time.Now()
	lookup := resolve.Lookup{
		Service:    "herdr.dir",
		Provider:   "cloudflare-quick",
		Endpoint:   upstream.URL,
		Generation: 1,
		IssuedAt:   now.UnixMilli(),
		ExpiresAt:  now.Add(time.Hour).UnixMilli(),
		Health:     "healthy",
		Candidates: []resolve.Candidate{{Kind: "loopback", Address: upstream.URL}},
	}
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": lookup,
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"herdr": true},
		Resolver: resolver,
		QuicMode: quicclient.ModeAuto,
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/x")
	if err != nil {
		t.Fatalf("request through proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "tcp-origin" {
		t.Fatalf("body = %q, want tcp-origin", body)
	}
	if upstreamHits == 0 {
		t.Fatal("TCP endpoint received no request")
	}
}

func TestNewServerRejectsUnknownQuicMode(t *testing.T) {
	_, err := NewServer(Config{Suffix: ".dir", QuicMode: "bogus"})
	if err == nil {
		t.Fatal("expected error for unknown quic mode")
	}
}
