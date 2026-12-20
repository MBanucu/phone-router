package quictransport

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"math/big"
	"testing"
	"time"

	"github.com/quic-go/quic-go"

	"github.com/MBanucu/phone-router/agent/quicstream"
)

func TestConfigDefaultsIdleTimeoutAndDisables0RTT(t *testing.T) {
	config, err := Config(0)
	if err != nil {
		t.Fatalf("Config(0): %v", err)
	}
	if config.MaxIdleTimeout != DefaultIdleTimeout {
		t.Fatalf("MaxIdleTimeout = %v, want %v", config.MaxIdleTimeout, DefaultIdleTimeout)
	}
	if config.MaxIncomingStreams != MaxIncomingStreams {
		t.Fatalf("MaxIncomingStreams = %d, want %d", config.MaxIncomingStreams, MaxIncomingStreams)
	}
	if config.MaxIncomingUniStreams >= 0 {
		t.Fatalf("MaxIncomingUniStreams = %d, want disabled negative value", config.MaxIncomingUniStreams)
	}
	if config.Allow0RTT {
		t.Fatal("Allow0RTT = true, want false")
	}
	if config.EnableDatagrams {
		t.Fatal("EnableDatagrams = true, want false")
	}
	if len(config.Versions) != 1 || config.Versions[0] != quic.Version1 {
		t.Fatalf("Versions = %v, want only QUIC v1", config.Versions)
	}
}

func TestConfigAcceptsBoundedIdleTimeout(t *testing.T) {
	for _, timeout := range []time.Duration{MinIdleTimeout, MaxIdleTimeout} {
		config, err := Config(timeout)
		if err != nil {
			t.Fatalf("Config(%v): %v", timeout, err)
		}
		if config.MaxIdleTimeout != timeout {
			t.Fatalf("MaxIdleTimeout = %v, want %v", config.MaxIdleTimeout, timeout)
		}
	}
}

func TestConfigRejectsIdleTimeoutOutsideBounds(t *testing.T) {
	for _, timeout := range []time.Duration{-time.Second, MinIdleTimeout - time.Millisecond, MaxIdleTimeout + time.Millisecond} {
		if _, err := Config(timeout); err == nil {
			t.Fatalf("Config(%v) succeeded, want error", timeout)
		}
	}
}

func TestLoopbackPRQ1ProbeOverQUICv1(t *testing.T) {
	certificate, roots := selfSignedCertificate(t, "demo.dir")
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	serverConfig, err := Config(0)
	if err != nil {
		t.Fatalf("Config server: %v", err)
	}
	listener, err := quic.ListenAddr("127.0.0.1:0", serverTLSConfig(certificate), serverConfig)
	if err != nil {
		t.Fatalf("ListenAddr: %v", err)
	}
	defer listener.Close()

	type serverResult struct {
		version quic.Version
		alpn    string
		header  quicstream.Header
		status  quicstream.ProbeStatus
		err     error
	}
	results := make(chan serverResult, 1)
	go func() {
		var result serverResult
		conn, acceptErr := listener.Accept(ctx)
		if acceptErr != nil {
			result.err = acceptErr
			results <- result
			return
		}
		state := conn.ConnectionState()
		result.version = state.Version
		result.alpn = state.TLS.NegotiatedProtocol
		stream, streamErr := conn.AcceptStream(ctx)
		if streamErr != nil {
			result.err = streamErr
			results <- result
			return
		}
		result.header, result.err = quicstream.ReadHeader(stream)
		if result.err == nil {
			result.status = quicstream.ProbeEstablished
			result.err = quicstream.WriteProbeStatus(stream, result.status)
		}
		if closeErr := stream.Close(); result.err == nil {
			result.err = closeErr
		}
		results <- result
	}()

	clientConfig, err := Config(0)
	if err != nil {
		t.Fatalf("Config client: %v", err)
	}
	clientTLS := &tls.Config{
		RootCAs:    roots,
		ServerName: "demo.dir",
		NextProtos: []string{ALPN},
		MinVersion: tls.VersionTLS13,
	}
	conn, err := quic.DialAddr(ctx, listener.Addr().String(), clientTLS, clientConfig)
	if err != nil {
		t.Fatalf("DialAddr: %v", err)
	}
	defer conn.CloseWithError(0, "test done")
	state := conn.ConnectionState()
	if state.Version != quic.Version1 {
		t.Fatalf("negotiated QUIC version = %v, want v1", state.Version)
	}
	if state.TLS.NegotiatedProtocol != ALPN {
		t.Fatalf("negotiated ALPN = %q, want %q", state.TLS.NegotiatedProtocol, ALPN)
	}
	if state.Used0RTT {
		t.Fatal("connection used 0-RTT, want disabled")
	}

	stream, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatalf("OpenStreamSync: %v", err)
	}
	header, err := quicstream.EncodeHeader(quicstream.TypeProbe, "demo.dir")
	if err != nil {
		t.Fatalf("EncodeHeader: %v", err)
	}
	if _, err := stream.Write(header); err != nil {
		t.Fatalf("write probe header: %v", err)
	}
	if err := stream.Close(); err != nil {
		t.Fatalf("close probe write side: %v", err)
	}
	status, err := quicstream.ReadProbeStatus(stream)
	if err != nil {
		t.Fatalf("ReadProbeStatus: %v", err)
	}
	if status != quicstream.ProbeEstablished {
		t.Fatalf("probe status = %v, want established", status)
	}

	result := <-results
	if result.err != nil {
		t.Fatalf("server side: %v", result.err)
	}
	if result.version != quic.Version1 {
		t.Fatalf("server negotiated QUIC version = %v, want v1", result.version)
	}
	if result.alpn != ALPN {
		t.Fatalf("server negotiated ALPN = %q, want %q", result.alpn, ALPN)
	}
	if result.header.Type != quicstream.TypeProbe || result.header.Name != "demo.dir" {
		t.Fatalf("server header = %+v, want PROBE demo.dir", result.header)
	}
	if result.status != quicstream.ProbeEstablished {
		t.Fatalf("server status = %v, want established", result.status)
	}
}

func TestLoopbackHandshakeRejectsUnknownALPN(t *testing.T) {
	certificate, roots := selfSignedCertificate(t, "demo.dir")
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	serverConfig, err := Config(0)
	if err != nil {
		t.Fatalf("Config server: %v", err)
	}
	listener, err := quic.ListenAddr("127.0.0.1:0", serverTLSConfig(certificate), serverConfig)
	if err != nil {
		t.Fatalf("ListenAddr: %v", err)
	}
	defer listener.Close()

	clientConfig, err := Config(0)
	if err != nil {
		t.Fatalf("Config client: %v", err)
	}
	clientTLS := &tls.Config{
		RootCAs:    roots,
		ServerName: "demo.dir",
		NextProtos: []string{"phone-router-quic/2"},
		MinVersion: tls.VersionTLS13,
	}
	if conn, err := quic.DialAddr(ctx, listener.Addr().String(), clientTLS, clientConfig); err == nil {
		conn.CloseWithError(0, "test done")
		t.Fatal("DialAddr succeeded with unknown ALPN, want error")
	}
}

func serverTLSConfig(certificate tls.Certificate) *tls.Config {
	return &tls.Config{
		Certificates: []tls.Certificate{certificate},
		NextProtos:   []string{ALPN},
		MinVersion:   tls.VersionTLS13,
	}
}

func selfSignedCertificate(t *testing.T, dnsName string) (tls.Certificate, *x509.CertPool) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate key: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: dnsName},
		DNSNames:              []string{dnsName},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(time.Hour),
		KeyUsage:              x509.KeyUsageDigitalSignature | x509.KeyUsageCertSign,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create certificate: %v", err)
	}
	parsed, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatalf("parse certificate: %v", err)
	}
	roots := x509.NewCertPool()
	roots.AddCert(parsed)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, roots
}
