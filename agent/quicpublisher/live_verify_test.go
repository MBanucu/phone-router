package quicpublisher

import (
	"context"
	"crypto/tls"
	"net"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/quicstream"
	"github.com/MBanucu/phone-router/agent/quictransport"
	"github.com/quic-go/quic-go"
)

// TestQuicLiveVerifyDemoDir is the automated live check behind
// scripts/verify-quic-live.sh. It exercises the publisher QUIC listener
// with demo.dir end to end: TLS 1.3 handshake, ALPN, PRQ1 PROBE and DATA
// relay, plus fail-closed handling of an unknown service name.
func TestQuicLiveVerifyDemoDir(t *testing.T) {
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
	qcfg, err := quictransport.Config(0)
	if err != nil {
		t.Fatal(err)
	}

	conn, err := quic.DialAddr(ctx, server.Addr().String(), clientTLS, qcfg)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.CloseWithError(0, "done")

	// PROBE round trip.
	stream, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	header, err := quicstream.EncodeHeader(quicstream.TypeProbe, "demo.dir")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := stream.Write(header); err != nil {
		t.Fatal(err)
	}
	stream.Close()
	status, err := quicstream.ReadProbeStatus(stream)
	if err != nil {
		t.Fatal(err)
	}
	if status != quicstream.ProbeEstablished {
		t.Fatalf("probe status = %v, want established", status)
	}

	// DATA relay.
	stream2, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	dataHeader, err := quicstream.EncodeHeader(quicstream.TypeData, "demo.dir")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := stream2.Write(dataHeader); err != nil {
		t.Fatal(err)
	}
	if _, err := stream2.Write([]byte("hello")); err != nil {
		t.Fatal(err)
	}
	stream2.Close()
	buf := make([]byte, 1024)
	n, err := stream2.Read(buf)
	if err != nil && n == 0 {
		t.Fatalf("data read error: %v", err)
	}
	if string(buf[:n]) != "echo:hello" {
		t.Fatalf("got %q, want echo:hello", string(buf[:n]))
	}

	// Unknown service name fails closed.
	stream3, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	badHeader, err := quicstream.EncodeHeader(quicstream.TypeProbe, "other.dir")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := stream3.Write(badHeader); err != nil {
		t.Fatal(err)
	}
	stream3.Close()
	readBuf := make([]byte, 1)
	_, err = stream3.Read(readBuf)
	if err == nil {
		t.Fatal("expected error reading from rejected stream")
	}

	// Verify TLS version is 1.3.
	state := conn.ConnectionState()
	if state.TLS.Version != tls.VersionTLS13 {
		t.Fatalf("TLS version = %x, want 1.3", state.TLS.Version)
	}
}
