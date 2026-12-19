package egressproxy_test

import (
	"context"
	"crypto/tls"
	"net"
	"net/url"
	"os"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/egressproxy"
)

// liveProxyURL combines PHONE_ROUTER_LIVE_EGRESS_PROXY with optional separate
// PHONE_ROUTER_LIVE_EGRESS_PROXY_USER/_PASSWORD credentials so secrets stay out
// of shell arguments and unit logs.
func liveProxyURL(getenv func(string) string) (string, error) {
	raw := getenv("PHONE_ROUTER_LIVE_EGRESS_PROXY")
	user := getenv("PHONE_ROUTER_LIVE_EGRESS_PROXY_USER")
	if raw == "" || user == "" {
		return raw, nil
	}
	parsed, err := url.Parse(raw)
	if err != nil {
		return "", err
	}
	parsed.User = url.UserPassword(user, getenv("PHONE_ROUTER_LIVE_EGRESS_PROXY_PASSWORD"))
	return parsed.String(), nil
}

// TestLiveEgressProxySmoke is the opt-in live smoke check. It runs only when
// PHONE_ROUTER_LIVE_EGRESS_PROXY is set; PHONE_ROUTER_LIVE_EGRESS_TARGET
// overrides the default example.com:443 TLS target. It ignores ambient
// NO_PROXY so the proxy path is always exercised.
func TestLiveEgressProxySmoke(t *testing.T) {
	proxyURL, err := liveProxyURL(os.Getenv)
	if err != nil {
		t.Fatalf("parse PHONE_ROUTER_LIVE_EGRESS_PROXY: %v", err)
	}
	if proxyURL == "" {
		t.Skip("set PHONE_ROUTER_LIVE_EGRESS_PROXY to run the live egress proxy smoke")
	}
	target := os.Getenv("PHONE_ROUTER_LIVE_EGRESS_TARGET")
	if target == "" {
		target = "example.com:443"
	}
	host, _, err := net.SplitHostPort(target)
	if err != nil {
		t.Fatalf("invalid PHONE_ROUTER_LIVE_EGRESS_TARGET %q: %v", target, err)
	}
	dialer, err := egressproxy.NewDialer(proxyURL, "", 15*time.Second)
	if err != nil {
		t.Fatalf("NewDialer from PHONE_ROUTER_LIVE_EGRESS_PROXY: %v", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	connection, err := dialer.DialContext(ctx, "tcp", target)
	if err != nil {
		t.Fatalf("live CONNECT to %s: %v", target, err)
	}
	defer connection.Close()
	tlsConnection := tls.Client(connection, &tls.Config{MinVersion: tls.VersionTLS12, ServerName: host})
	if err := tlsConnection.HandshakeContext(ctx); err != nil {
		t.Fatalf("live TLS handshake to %s: %v", target, err)
	}
	t.Logf("live egress proxy CONNECT and TLS handshake to %s succeeded", target)
}
