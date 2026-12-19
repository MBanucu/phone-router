package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

type cliTestAuthority struct {
	cert *x509.Certificate
	key  *ecdsa.PrivateKey
}

func newCLITestAuthority(t *testing.T) cliTestAuthority {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate CA key: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "phone-router cli test CA"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(48 * time.Hour),
		KeyUsage:              x509.KeyUsageCertSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create CA certificate: %v", err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatalf("parse CA certificate: %v", err)
	}
	return cliTestAuthority{cert: cert, key: key}
}

func (a cliTestAuthority) roots() *x509.CertPool {
	pool := x509.NewCertPool()
	pool.AddCert(a.cert)
	return pool
}

func (a cliTestAuthority) writeFiles(t *testing.T, dir, name string) {
	t.Helper()
	writeCLIFile(t, dir, "ca-cert.pem", string(pem.EncodeToMemory(&pem.Block{
		Type: "CERTIFICATE", Bytes: a.cert.Raw,
	})))
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate leaf key: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber:          big.NewInt(2),
		Subject:               pkix.Name{CommonName: name},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(time.Hour),
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
		DNSNames:              []string{name},
	}
	der, err := x509.CreateCertificate(rand.Reader, template, a.cert, &key.PublicKey, a.key)
	if err != nil {
		t.Fatalf("create leaf certificate: %v", err)
	}
	keyDER, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		t.Fatalf("marshal leaf key: %v", err)
	}
	writeCLIFile(t, dir, name+".cert.pem", string(pem.EncodeToMemory(&pem.Block{
		Type: "CERTIFICATE", Bytes: der,
	})))
	keyPath := filepath.Join(dir, name+".key.pem")
	writeCLIFile(t, dir, name+".key.pem", string(pem.EncodeToMemory(&pem.Block{
		Type: "EC PRIVATE KEY", Bytes: keyDER,
	})))
	if err := os.Chmod(keyPath, 0o600); err != nil {
		t.Fatalf("chmod leaf key: %v", err)
	}
}

func TestRunLocalProxyTerminatesTLSAndForwardsDecryptedRequest(t *testing.T) {
	authority := newCLITestAuthority(t)
	certDir := t.TempDir()
	authority.writeFiles(t, certDir, "herdr.dir")
	var upstreamHost string
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		upstreamHost = request.Host
		fmt.Fprint(writer, "cli-tls-origin")
	}))
	t.Cleanup(upstream.Close)
	now := time.Now()
	directory := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		fmt.Fprintf(writer,
			`{"service":"herdr.dir","provider":"cloudflare-quick","endpoint":%q,`+
				`"generation":7,"issuedAt":%d,"expiresAt":%d,"health":"healthy","candidates":[]}`,
			upstream.URL, now.UnixMilli(), now.Add(10*time.Minute).UnixMilli())
	}))
	t.Cleanup(directory.Close)
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "resolver-c",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`, directory.URL))
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(
			ctx,
			[]string{
				"--config", configPath,
				"local-proxy", "--listen", "127.0.0.1:0", "--suffix", ".dir",
				"--tls-cert-dir", certDir,
			},
			tokenEnv,
			stdout,
			stderr,
		)
	}()
	proxyAddress := waitForListeningAddress(t, stdout)
	connection, err := tls.DialWithDialer(
		&net.Dialer{Timeout: 2 * time.Second},
		"tcp",
		proxyAddress,
		&tls.Config{
			MinVersion: tls.VersionTLS12,
			ServerName: "herdr.dir",
			RootCAs:    authority.roots(),
		},
	)
	if err != nil {
		t.Fatalf("TLS dial local-proxy: %v; stderr: %s", err, stderr.String())
	}
	if _, err := io.WriteString(connection,
		"GET /from-cli-tls HTTP/1.1\r\nHost: herdr.dir\r\nConnection: close\r\n\r\n"); err != nil {
		connection.Close()
		t.Fatalf("write TLS request: %v", err)
	}
	response, err := io.ReadAll(connection)
	connection.Close()
	if err != nil {
		t.Fatalf("read local-proxy TLS response: %v; stderr: %s", err, stderr.String())
	}
	if !strings.Contains(string(response), "cli-tls-origin") {
		t.Fatalf("response = %q, want cli-tls-origin", response)
	}
	if upstreamHost != "herdr.dir" {
		t.Errorf("upstream Host = %q, want herdr.dir", upstreamHost)
	}
	cancel()
	select {
	case code := <-result:
		if code != 0 {
			t.Fatalf("local-proxy exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
	case <-time.After(2 * time.Second):
		t.Fatal("local-proxy did not stop after cancellation")
	}
	if strings.Contains(stdout.String(), cliToken) || strings.Contains(stderr.String(), cliToken) {
		t.Fatal("local-proxy output leaked the token")
	}
}
