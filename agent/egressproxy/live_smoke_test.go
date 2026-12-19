package egressproxy_test

import (
	"context"
	"crypto/tls"
	"net"
	"os"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/egressproxy"
)

// TestLiveEgressProxySmoke is the opt-in live smoke check. It runs only when
// PHONE_ROUTER_LIVE_EGRESS_PROXY is set; PHONE_ROUTER_LIVE_EGRESS_TARGET
// overrides the default example.com:443 TLS target.
func TestLiveEgressProxySmoke(t *testing.T) {
	proxyURL := os.Getenv("PHONE_ROUTER_LIVE_EGRESS_PROXY")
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
	dialer, err := egressproxy.NewDialer(proxyURL, os.Getenv("NO_PROXY"), 15*time.Second)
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
