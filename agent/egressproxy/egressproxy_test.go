package egressproxy_test

import (
	"context"
	"encoding/base64"
	"errors"
	"io"
	"net"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/egressproxy"
	"github.com/MBanucu/phone-router/agent/internal/fakeconnect"
)

func startEcho(t *testing.T) (string, *atomic.Int64) {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen echo: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	var hits atomic.Int64
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			hits.Add(1)
			go func() {
				defer connection.Close()
				_, _ = io.Copy(connection, connection)
			}()
		}
	}()
	return listener.Addr().String(), &hits
}

func TestDialTunnelsThroughConnectProxyWithBasicAuth(t *testing.T) {
	echoAddress, _ := startEcho(t)
	proxy, err := fakeconnect.New(func(string) (net.Conn, error) {
		return net.Dial("tcp", echoAddress)
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	dialer, err := egressproxy.NewDialer(
		"http://proxy-user:proxy-secret@"+proxy.Listener.Addr().String(), "", 2*time.Second)
	if err != nil {
		t.Fatalf("NewDialer with live proxy: %v", err)
	}

	connection, err := dialer.DialContext(context.Background(), "tcp", "lease.example.test:443")
	if err != nil {
		t.Fatalf("DialContext: %v", err)
	}
	defer connection.Close()
	if _, err := io.WriteString(connection, "ping"); err != nil {
		t.Fatalf("write tunnel: %v", err)
	}
	buffer := make([]byte, 4)
	if _, err := io.ReadFull(connection, buffer); err != nil {
		t.Fatalf("read tunnel: %v", err)
	}
	if string(buffer) != "ping" {
		t.Fatalf("tunnel echo = %q, want ping", buffer)
	}
	requests := proxy.Requests()
	if len(requests) != 1 {
		t.Fatalf("proxy requests = %+v, want one", requests)
	}
	if requests[0].Method != "CONNECT" || requests[0].Target != "lease.example.test:443" {
		t.Errorf("CONNECT request = %+v", requests[0])
	}
	wantAuth := "Basic " + base64.StdEncoding.EncodeToString([]byte("proxy-user:proxy-secret"))
	if requests[0].Auth != wantAuth {
		t.Errorf("Proxy-Authorization = %q, want basic auth", requests[0].Auth)
	}
}

func TestDialProxyFailureNeverLeaksCredentials(t *testing.T) {
	secret := "proxy-secret-value"
	proxy, err := fakeconnect.New(nil, func(fakeconnect.Request) string {
		return "HTTP/1.1 407 Proxy Authentication Required\r\n\r\n"
	})
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	dialer, err := egressproxy.NewDialer(
		"http://proxy-user:"+secret+"@"+proxy.Listener.Addr().String(), "", 2*time.Second)
	if err != nil {
		t.Fatalf("NewDialer: %v", err)
	}
	_, err = dialer.DialContext(context.Background(), "tcp", "lease.example.test:443")
	if err == nil {
		t.Fatal("DialContext = nil, want proxy auth failure")
	}
	for _, forbidden := range []string{secret, "proxy-user", base64.StdEncoding.EncodeToString([]byte("proxy-user:" + secret))} {
		if strings.Contains(err.Error(), forbidden) {
			t.Fatalf("DialContext error leaked credential %q: %v", forbidden, err)
		}
	}
}

func TestDialRejectsMalformedProxyResponseAndOversizedHeaders(t *testing.T) {
	cases := []struct {
		name     string
		response string
	}{
		{"gateway error", "HTTP/1.1 502 Bad Gateway\r\n\r\n"},
		{"not an HTTP status", "garbage\r\n\r\n"},
		{"oversized header", "HTTP/1.1 200 OK\r\nX-Big: " + strings.Repeat("a", 64*1024) + "\r\n\r\n"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			proxy, err := fakeconnect.New(nil, func(fakeconnect.Request) string { return tc.response })
			if err != nil {
				t.Fatalf("start fake proxy: %v", err)
			}
			t.Cleanup(proxy.Close)
			dialer, err := egressproxy.NewDialer("http://"+proxy.Listener.Addr().String(), "", time.Second)
			if err != nil {
				t.Fatalf("NewDialer: %v", err)
			}
			if _, err := dialer.DialContext(context.Background(), "tcp", "lease.example.test:443"); err == nil {
				t.Fatal("DialContext = nil, want fail-closed rejection")
			}
		})
	}
}

func TestNoProxyBypassesMatchingTargetsWithoutTouchingProxy(t *testing.T) {
	echoAddress, hits := startEcho(t)
	proxyHits := &atomic.Int64{}
	proxy, err := fakeconnect.New(func(string) (net.Conn, error) {
		proxyHits.Add(1)
		return nil, errors.New("proxy must not be used")
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	noProxy := "127.0.0.1, localhost, .example.test, *.internal.test:443"
	dialer, err := egressproxy.NewDialer("http://"+proxy.Listener.Addr().String(), noProxy, time.Second)
	if err != nil {
		t.Fatalf("NewDialer: %v", err)
	}

	connection, err := dialer.DialContext(context.Background(), "tcp", echoAddress)
	if err != nil {
		t.Fatalf("bypass dial: %v", err)
	}
	io.WriteString(connection, "x")
	buffer := make([]byte, 1)
	if _, err := io.ReadFull(connection, buffer); err != nil {
		t.Fatalf("read direct echo: %v", err)
	}
	connection.Close()
	if proxyHits.Load() != 0 || hits.Load() != 1 {
		t.Fatalf("proxy hits = %d, direct hits = %d, want 0 and 1", proxyHits.Load(), hits.Load())
	}
	if _, err := dialer.DialContext(context.Background(), "tcp", "other.test:443"); err == nil {
		t.Fatal("non-bypassed dial unexpectedly succeeded without proxy mapping")
	}
	if proxyHits.Load() != 1 {
		t.Fatalf("non-bypassed proxy hits = %d, want 1", proxyHits.Load())
	}
}

func TestNormalizeAndRedactProxyURLNeverExposeCredentials(t *testing.T) {
	normalized, err := egressproxy.Normalize("HTTP://user:secret@Proxy.Example.Test:8080")
	if err != nil {
		t.Fatalf("Normalize: %v", err)
	}
	if normalized != "http://user:secret@proxy.example.test:8080" {
		t.Fatalf("normalized = %q", normalized)
	}
	redacted := egressproxy.Redact(normalized)
	if strings.Contains(redacted, "user") || strings.Contains(redacted, "secret") {
		t.Fatalf("redacted URL leaked credentials: %q", redacted)
	}
	if !strings.Contains(redacted, "proxy.example.test:8080") {
		t.Fatalf("redacted URL lost proxy address: %q", redacted)
	}
	for _, bad := range []string{
		"",
		"socks5://proxy.example.test:1080",
		"http://",
		"http://proxy.example.test/path",
		"http://proxy.example.test?q=1",
		"http://proxy.example.test\r\nX: y",
		"http://user:bad\x01@proxy.example.test:8080",
	} {
		_, err := egressproxy.Normalize(bad)
		if err == nil {
			t.Errorf("Normalize(%q) = nil, want rejection", bad)
			continue
		}
		for _, secret := range []string{"secret", "user", "bad"} {
			if strings.Contains(err.Error(), secret) {
				t.Errorf("Normalize(%q) error leaked input: %v", bad, err)
				break
			}
		}
	}
	_, err = egressproxy.NewDialer("http://user:topsecret@", "", time.Second)
	if err == nil || strings.Contains(err.Error(), "topsecret") || strings.Contains(err.Error(), "user") {
		t.Fatalf("NewDialer error = %v, want credential-free failure", err)
	}
}

func TestDialAcceptsAny2xxConnectStatus(t *testing.T) {
	for _, status := range []string{
		"HTTP/1.1 200 Connection Established\r\n\r\n",
		"HTTP/1.1 201 Created\r\n\r\n",
		"HTTP/1.1 204 No Content\r\n\r\n",
	} {
		t.Run(status, func(t *testing.T) {
			echoAddress, _ := startEcho(t)
			proxy, err := fakeconnect.New(func(string) (net.Conn, error) {
				return net.Dial("tcp", echoAddress)
			}, func(fakeconnect.Request) string { return status })
			if err != nil {
				t.Fatalf("start fake proxy: %v", err)
			}
			t.Cleanup(proxy.Close)
			dialer, err := egressproxy.NewDialer("http://"+proxy.Listener.Addr().String(), "", time.Second)
			if err != nil {
				t.Fatalf("NewDialer: %v", err)
			}
			connection, err := dialer.DialContext(context.Background(), "tcp", "lease.example.test:443")
			if err != nil {
				t.Fatalf("DialContext with %q: %v", status, err)
			}
			defer connection.Close()
			if _, err := io.WriteString(connection, "ok"); err != nil {
				t.Fatalf("write tunnel: %v", err)
			}
			buffer := make([]byte, 2)
			if _, err := io.ReadFull(connection, buffer); err != nil {
				t.Fatalf("read tunnel: %v", err)
			}
			if string(buffer) != "ok" {
				t.Fatalf("tunnel echo = %q, want ok", buffer)
			}
		})
	}
}

func TestDialReportsProxyAuthChallengeWithoutCredentials(t *testing.T) {
	proxy, err := fakeconnect.New(nil, func(fakeconnect.Request) string {
		return "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"proxy\"\r\n\r\n"
	})
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	dialer, err := egressproxy.NewDialer(
		"http://proxy-user:proxy-secret@"+proxy.Listener.Addr().String(), "", time.Second)
	if err != nil {
		t.Fatalf("NewDialer: %v", err)
	}
	_, err = dialer.DialContext(context.Background(), "tcp", "lease.example.test:443")
	if err == nil {
		t.Fatal("DialContext = nil, want auth challenge failure")
	}
	message := err.Error()
	if !strings.Contains(message, "407") || !strings.Contains(message, "Basic") {
		t.Fatalf("DialContext error = %q, want HTTP 407 and Basic auth challenge", message)
	}
	for _, forbidden := range []string{"proxy-user", "proxy-secret"} {
		if strings.Contains(message, forbidden) {
			t.Fatalf("DialContext error leaked credential %q: %v", forbidden, err)
		}
	}
}

func TestDefaultNoProxyBypassesLoopbackTargets(t *testing.T) {
	echoAddress, hits := startEcho(t)
	proxyHits := &atomic.Int64{}
	proxy, err := fakeconnect.New(func(string) (net.Conn, error) {
		proxyHits.Add(1)
		return nil, errors.New("proxy must not be used for loopback")
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	dialer, err := egressproxy.NewDialer("http://"+proxy.Listener.Addr().String(), "", time.Second)
	if err != nil {
		t.Fatalf("NewDialer: %v", err)
	}
	connection, err := dialer.DialContext(context.Background(), "tcp", echoAddress)
	if err != nil {
		t.Fatalf("loopback dial with no NO_PROXY: %v", err)
	}
	io.WriteString(connection, "x")
	buffer := make([]byte, 1)
	if _, err := io.ReadFull(connection, buffer); err != nil {
		t.Fatalf("read loopback echo: %v", err)
	}
	connection.Close()
	if proxyHits.Load() != 0 || hits.Load() != 1 {
		t.Fatalf("proxy hits = %d, direct hits = %d, want 0 and 1", proxyHits.Load(), hits.Load())
	}
}

func TestNormalizeCanonicalizesIPv6ProxyHostsAndRedactsCredentials(t *testing.T) {
	normalized, err := egressproxy.Normalize("HTTP://user:secret@[0:0:0:0:0:0:0:1]:8080")
	if err != nil {
		t.Fatalf("Normalize IPv6: %v", err)
	}
	if normalized != "http://user:secret@[::1]:8080" {
		t.Fatalf("normalized IPv6 = %q, want http://user:secret@[::1]:8080", normalized)
	}
	redacted := egressproxy.Redact(normalized)
	if strings.Contains(redacted, "user") || strings.Contains(redacted, "secret") {
		t.Fatalf("redacted IPv6 URL leaked credentials: %q", redacted)
	}
	if !strings.Contains(redacted, "[::1]:8080") {
		t.Fatalf("redacted IPv6 URL lost address: %q", redacted)
	}
}

func TestDialResolvesProxyHostnameThroughLocalhost(t *testing.T) {
	echoAddress, _ := startEcho(t)
	proxy, err := fakeconnect.New(func(string) (net.Conn, error) {
		return net.Dial("tcp", echoAddress)
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	_, port, err := net.SplitHostPort(proxy.Listener.Addr().String())
	if err != nil {
		t.Fatalf("split proxy address: %v", err)
	}
	dialer, err := egressproxy.NewDialer("http://localhost:"+port, "", 2*time.Second)
	if err != nil {
		t.Fatalf("NewDialer hostname: %v", err)
	}
	connection, err := dialer.DialContext(context.Background(), "tcp", "lease.example.test:443")
	if err != nil {
		t.Fatalf("DialContext via localhost proxy: %v", err)
	}
	defer connection.Close()
	if _, err := io.WriteString(connection, "hi"); err != nil {
		t.Fatalf("write tunnel: %v", err)
	}
	buffer := make([]byte, 2)
	if _, err := io.ReadFull(connection, buffer); err != nil {
		t.Fatalf("read tunnel: %v", err)
	}
}
