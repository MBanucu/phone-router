package quicpublisher

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"math/big"
	"net"
	"testing"
	"time"

	"os"

	"github.com/MBanucu/phone-router/agent/quicstream"
	"github.com/MBanucu/phone-router/agent/quictransport"
	"github.com/quic-go/quic-go"
)

func TestNewRejectsMissingServicesAndBadKeyMode(t *testing.T) {
	if _, err := New(Config{CertFile: "c", KeyFile: "k"}); err == nil {
		t.Fatal("New without services succeeded, want error")
	}
	dir := t.TempDir()
	cert, key := writeCertFiles(t, dir, "demo.dir")
	if err := os.Chmod(key, 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := New(Config{CertFile: cert, KeyFile: key, Services: map[string]int{"demo.dir": 1}}); err == nil {
		t.Fatal("New with loose key mode succeeded, want error")
	}
}

func TestLoopbackProbeOverPublisherListener(t *testing.T) {
	dir := t.TempDir()
	certFile, keyFile := writeCertFiles(t, dir, "demo.dir")

	// Origin TCP server.
	originListener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer originListener.Close()
	originPort := originListener.Addr().(*net.TCPAddr).Port
	go func() {
		for {
			conn, err := originListener.Accept()
			if err != nil {
				return
			}
			conn.Close()
		}
	}()

	server, err := New(Config{
		ListenAddr: "127.0.0.1:0",
		CertFile:   certFile,
		KeyFile:    keyFile,
		Services:   map[string]int{"demo.dir": originPort},
	})
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	go func() { _ = server.ListenAndServe(ctx) }()
	// Wait for listen.
	deadline := time.Now().Add(2 * time.Second)
	for server.Addr() == nil && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	if server.Addr() == nil {
		t.Fatal("server did not start listening")
	}

	roots := loadRoots(t, certFile)
	clientTLS := &tls.Config{
		RootCAs:    roots,
		ServerName: "demo.dir",
		NextProtos: []string{quictransport.ALPN},
		MinVersion: tls.VersionTLS13,
	}
	qcfg, _ := quictransport.Config(0)
	conn, err := quic.DialAddr(ctx, server.Addr().String(), clientTLS, qcfg)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.CloseWithError(0, "done")

	stream, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	header, _ := quicstream.EncodeHeader(quicstream.TypeProbe, "demo.dir")
	stream.Write(header)
	stream.Close()
	status, err := quicstream.ReadProbeStatus(stream)
	if err != nil {
		t.Fatal(err)
	}
	if status != quicstream.ProbeEstablished {
		t.Fatalf("probe status = %v, want established", status)
	}
}

func TestLoopbackDataRelay(t *testing.T) {
	dir := t.TempDir()
	certFile, keyFile := writeCertFiles(t, dir, "demo.dir")

	originListener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer originListener.Close()
	originPort := originListener.Addr().(*net.TCPAddr).Port
	go func() {
		for {
			conn, err := originListener.Accept()
			if err != nil {
				return
			}
			go func(c net.Conn) {
				defer c.Close()
				buf := make([]byte, 1024)
				n, _ := c.Read(buf)
				c.Write([]byte("echo:" + string(buf[:n])))
			}(conn)
		}
	}()

	server, err := New(Config{
		ListenAddr: "127.0.0.1:0",
		CertFile:   certFile,
		KeyFile:    keyFile,
		Services:   map[string]int{"demo.dir": originPort},
	})
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	go func() { _ = server.ListenAndServe(ctx) }()
	deadline := time.Now().Add(2 * time.Second)
	for server.Addr() == nil && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}

	roots := loadRoots(t, certFile)
	clientTLS := &tls.Config{
		RootCAs:    roots,
		ServerName: "demo.dir",
		NextProtos: []string{quictransport.ALPN},
		MinVersion: tls.VersionTLS13,
	}
	qcfg, _ := quictransport.Config(0)
	conn, err := quic.DialAddr(ctx, server.Addr().String(), clientTLS, qcfg)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.CloseWithError(0, "done")

	stream, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	header, _ := quicstream.EncodeHeader(quicstream.TypeData, "demo.dir")
	stream.Write(header)
	stream.Write([]byte("hello"))
	// half-close write side
	stream.Close()
	buf := make([]byte, 1024)
	n, _ := stream.Read(buf)
	if string(buf[:n]) != "echo:hello" {
		t.Fatalf("got %q, want echo:hello", string(buf[:n]))
	}
}

func TestPublisherRejectsUnknownServiceName(t *testing.T) {
	dir := t.TempDir()
	certFile, keyFile := writeCertFiles(t, dir, "demo.dir")
	server, err := New(Config{
		ListenAddr: "127.0.0.1:0",
		CertFile:   certFile,
		KeyFile:    keyFile,
		Services:   map[string]int{"demo.dir": 80},
	})
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	go func() { _ = server.ListenAndServe(ctx) }()
	deadline := time.Now().Add(2 * time.Second)
	for server.Addr() == nil && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	roots := loadRoots(t, certFile)
	clientTLS := &tls.Config{
		RootCAs:    roots,
		ServerName: "demo.dir",
		NextProtos: []string{quictransport.ALPN},
		MinVersion: tls.VersionTLS13,
	}
	qcfg, _ := quictransport.Config(0)
	conn, err := quic.DialAddr(ctx, server.Addr().String(), clientTLS, qcfg)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.CloseWithError(0, "done")
	stream, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	header, _ := quicstream.EncodeHeader(quicstream.TypeProbe, "other.dir")
	stream.Write(header)
	stream.Close()
	// expect stream error / reset
	buf := make([]byte, 1)
	_, err = stream.Read(buf)
	if err == nil {
		t.Fatal("expected error reading from rejected stream")
	}
}

// helpers

func writeCertFiles(t *testing.T, dir, dnsName string) (string, string) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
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
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	certFile := dir + "/cert.pem"
	keyFile := dir + "/key.pem"
	// write cert PEM
	certOut, _ := os.Create(certFile)
	pem.Encode(certOut, &pem.Block{Type: "CERTIFICATE", Bytes: der})
	certOut.Close()
	// write key PEM
	keyBytes, _ := x509.MarshalECPrivateKey(key)
	keyOut, _ := os.Create(keyFile)
	pem.Encode(keyOut, &pem.Block{Type: "EC PRIVATE KEY", Bytes: keyBytes})
	keyOut.Close()
	os.Chmod(keyFile, 0o600)
	return certFile, keyFile
}

func loadRoots(t *testing.T, certFile string) *x509.CertPool {
	t.Helper()
	data, err := os.ReadFile(certFile)
	if err != nil {
		t.Fatal(err)
	}
	pool := x509.NewCertPool()
	block, _ := pem.Decode(data)
	c2, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		t.Fatal(err)
	}
	pool.AddCert(c2)
	return pool
}
