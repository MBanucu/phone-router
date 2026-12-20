package trustbundle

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
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func newTestLeaf(
	t *testing.T,
	ca testCA,
	caKey *ecdsa.PrivateKey,
	name string,
	notBefore, notAfter time.Time,
) (tls.Certificate, string) {
	t.Helper()
	leafKey, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate leaf key: %v", err)
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		t.Fatalf("generate serial: %v", err)
	}
	block, _ := pem.Decode([]byte(ca.pem))
	if block == nil {
		t.Fatal("decode CA PEM")
	}
	caCert, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		t.Fatalf("parse CA certificate: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber:          serial,
		Subject:               pkix.Name{CommonName: name},
		DNSNames:              []string{name},
		NotBefore:             notBefore,
		NotAfter:              notAfter,
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, caCert, &leafKey.PublicKey, caKey)
	if err != nil {
		t.Fatalf("create leaf certificate: %v", err)
	}
	keyDER, err := x509.MarshalECPrivateKey(leafKey)
	if err != nil {
		t.Fatalf("marshal leaf key: %v", err)
	}
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	keyPEM := pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: keyDER})
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatalf("load leaf keypair: %v", err)
	}
	return pair, fingerprint(der)
}

func startTLSServer(t *testing.T, pair tls.Certificate) string {
	t.Helper()
	listener, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{
		Certificates: []tls.Certificate{pair},
	})
	if err != nil {
		t.Fatalf("listen TLS: %v", err)
	}
	t.Cleanup(func() { _ = listener.Close() })
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go func(c net.Conn) {
				defer c.Close()
				if tlsConn, ok := c.(*tls.Conn); ok {
					_ = tlsConn.Handshake()
				}
			}(conn)
		}
	}()
	return listener.Addr().String()
}

func TestVerifyBrowserTrustAcceptsDemoDirWithActiveBundleCA(t *testing.T) {
	now := time.Now().UTC()
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	stateDir := t.TempDir()
	basePath := filepath.Join(t.TempDir(), "base.pem")
	if err := os.WriteFile(basePath, []byte("BASE-ROOTS\n"), 0o644); err != nil {
		t.Fatalf("write base: %v", err)
	}
	systemPath := filepath.Join(stateDir, "ca-certificates.crt")
	envelope := signTestBundle(
		t, signer, 1, []testCA{ca}, nil, now.Add(-time.Minute), now.Add(time.Hour))
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(envelope)
	}))
	defer server.Close()
	installer := Installer{
		StateDir:         stateDir,
		SystemBundleFile: systemPath,
		BaseBundleFile:   basePath,
		Pins:             []string{signer.pin},
		Now:              func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("Install: %v", err)
	}
	pair, leafFingerprint := newTestLeaf(
		t, ca, ca.key, "demo.dir", now.Add(-time.Minute), now.Add(time.Hour))
	address := startTLSServer(t, pair)

	result, err := VerifyBrowserTrust(context.Background(), BrowserVerifyOptions{
		Name:     "demo.dir",
		Address:  address,
		CAFile:   systemPath,
		StateDir: stateDir,
		Now:      func() time.Time { return now },
	})
	if err != nil {
		t.Fatalf("VerifyBrowserTrust: %v", err)
	}
	if result.IssuerFingerprint != ca.fingerprint {
		t.Fatalf("issuer = %s, want %s", result.IssuerFingerprint, ca.fingerprint)
	}
	if result.LeafFingerprint != leafFingerprint {
		t.Fatalf("leaf = %s, want %s", result.LeafFingerprint, leafFingerprint)
	}
	if !result.StateChecked {
		t.Fatal("state check was not reported")
	}
}

func TestVerifyBrowserTrustRejectsUntrustedCA(t *testing.T) {
	now := time.Now().UTC()
	signer := newTestSigner(t)
	trusted := newTestCA(t, "ca-1", now)
	untrusted := newTestCA(t, "ca-2", now)
	stateDir := t.TempDir()
	systemPath := filepath.Join(stateDir, "ca-certificates.crt")
	envelope := signTestBundle(
		t, signer, 1, []testCA{trusted}, nil, now.Add(-time.Minute), now.Add(time.Hour))
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(envelope)
	}))
	defer server.Close()
	installer := Installer{
		StateDir:         stateDir,
		SystemBundleFile: systemPath,
		Pins:             []string{signer.pin},
		Now:              func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("Install: %v", err)
	}
	pair, _ := newTestLeaf(
		t, untrusted, untrusted.key, "demo.dir", now.Add(-time.Minute), now.Add(time.Hour))
	address := startTLSServer(t, pair)

	if _, err := VerifyBrowserTrust(context.Background(), BrowserVerifyOptions{
		Name:     "demo.dir",
		Address:  address,
		CAFile:   systemPath,
		StateDir: stateDir,
		Now:      func() time.Time { return now },
	}); err == nil {
		t.Fatal("VerifyBrowserTrust accepted a leaf from an untrusted CA")
	}
}

func TestVerifyBrowserTrustRejectsHostnameMismatch(t *testing.T) {
	now := time.Now().UTC()
	ca := newTestCA(t, "ca-1", now)
	caFile := filepath.Join(t.TempDir(), "ca.pem")
	if err := os.WriteFile(caFile, []byte(ca.pem), 0o644); err != nil {
		t.Fatalf("write CA file: %v", err)
	}
	pair, _ := newTestLeaf(
		t, ca, ca.key, "other.dir", now.Add(-time.Minute), now.Add(time.Hour))
	address := startTLSServer(t, pair)

	if _, err := VerifyBrowserTrust(context.Background(), BrowserVerifyOptions{
		Name:    "demo.dir",
		Address: address,
		CAFile:  caFile,
		Now:     func() time.Time { return now },
	}); err == nil {
		t.Fatal("VerifyBrowserTrust accepted a certificate for another name")
	}
}

func TestVerifyBrowserTrustRejectsMissingActiveCAInTrustStore(t *testing.T) {
	now := time.Now().UTC()
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	stateDir := t.TempDir()
	basePath := filepath.Join(t.TempDir(), "base.pem")
	if err := os.WriteFile(basePath, []byte("BASE-ROOTS\n"), 0o644); err != nil {
		t.Fatalf("write base: %v", err)
	}
	envelope := signTestBundle(
		t, signer, 1, []testCA{ca}, nil, now.Add(-time.Minute), now.Add(time.Hour))
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(envelope)
	}))
	defer server.Close()
	installer := Installer{
		StateDir:       stateDir,
		BaseBundleFile: basePath,
		Pins:           []string{signer.pin},
		Now:            func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("Install: %v", err)
	}
	pair, _ := newTestLeaf(
		t, ca, ca.key, "demo.dir", now.Add(-time.Minute), now.Add(time.Hour))
	address := startTLSServer(t, pair)

	if _, err := VerifyBrowserTrust(context.Background(), BrowserVerifyOptions{
		Name:     "demo.dir",
		Address:  address,
		CAFile:   basePath,
		StateDir: stateDir,
		Now:      func() time.Time { return now },
	}); err == nil {
		t.Fatal("VerifyBrowserTrust accepted a trust store without the active directory CA")
	}
}

func TestVerifyBrowserTrustRejectsRevokedCAStillInTrustStore(t *testing.T) {
	now := time.Now().UTC()
	signer := newTestSigner(t)
	oldCA := newTestCA(t, "ca-1", now)
	newCA := newTestCA(t, "ca-2", now)
	stateDir := t.TempDir()
	systemPath := filepath.Join(stateDir, "ca-certificates.crt")
	basePath := filepath.Join(t.TempDir(), "base.pem")
	if err := os.WriteFile(basePath, []byte("BASE-ROOTS\n"), 0o644); err != nil {
		t.Fatalf("write base: %v", err)
	}
	first := signTestBundle(
		t, signer, 1, []testCA{oldCA}, nil, now.Add(-time.Minute), now.Add(time.Hour))
	second := signTestBundle(
		t, signer, 2, []testCA{newCA}, []string{oldCA.fingerprint},
		now.Add(-time.Minute), now.Add(time.Hour))
	current := first
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(current)
	}))
	defer server.Close()
	installer := Installer{
		StateDir:         stateDir,
		SystemBundleFile: systemPath,
		BaseBundleFile:   basePath,
		Pins:             []string{signer.pin},
		Now:              func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("first Install: %v", err)
	}
	current = second
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("second Install: %v", err)
	}
	staleStore := filepath.Join(t.TempDir(), "stale-ca-bundle.pem")
	if err := os.WriteFile(staleStore, []byte(oldCA.pem+newCA.pem), 0o644); err != nil {
		t.Fatalf("write stale store: %v", err)
	}
	pair, _ := newTestLeaf(
		t, newCA, newCA.key, "demo.dir", now.Add(-time.Minute), now.Add(time.Hour))
	address := startTLSServer(t, pair)

	_, err := VerifyBrowserTrust(context.Background(), BrowserVerifyOptions{
		Name:     "demo.dir",
		Address:  address,
		CAFile:   staleStore,
		StateDir: stateDir,
		Now:      func() time.Time { return now },
	})
	if err == nil {
		t.Fatal("VerifyBrowserTrust accepted a trust store that still trusts a revoked CA")
	}
	if !strings.Contains(err.Error(), "revoked") {
		t.Fatalf("error = %v, want revoked CA failure", err)
	}
}

func TestVerifyBrowserTrustRejectsExpiredTrustState(t *testing.T) {
	now := time.Now().UTC()
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	stateDir := t.TempDir()
	systemPath := filepath.Join(stateDir, "ca-certificates.crt")
	envelope := signTestBundle(
		t, signer, 1, []testCA{ca}, nil, now.Add(-time.Minute), now.Add(time.Hour))
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(envelope)
	}))
	defer server.Close()
	installer := Installer{
		StateDir:         stateDir,
		SystemBundleFile: systemPath,
		Pins:             []string{signer.pin},
		Now:              func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("Install: %v", err)
	}
	pair, _ := newTestLeaf(
		t, ca, ca.key, "demo.dir", now.Add(-time.Minute), now.Add(2*time.Hour))
	address := startTLSServer(t, pair)

	_, err := VerifyBrowserTrust(context.Background(), BrowserVerifyOptions{
		Name:     "demo.dir",
		Address:  address,
		CAFile:   systemPath,
		StateDir: stateDir,
		Now:      func() time.Time { return now.Add(2 * time.Hour) },
	})
	if err == nil {
		t.Fatal("VerifyBrowserTrust accepted an expired trust state")
	}
	if !strings.Contains(err.Error(), "expired") {
		t.Fatalf("error = %v, want expired state failure", err)
	}
}

func TestVerifyBrowserTrustRejectsLeafFromNonActiveCA(t *testing.T) {
	now := time.Now().UTC()
	signer := newTestSigner(t)
	activeCA := newTestCA(t, "ca-1", now)
	otherCA := newTestCA(t, "ca-2", now)
	stateDir := t.TempDir()
	systemPath := filepath.Join(stateDir, "ca-certificates.crt")
	basePath := filepath.Join(t.TempDir(), "base.pem")
	if err := os.WriteFile(basePath, []byte("BASE-ROOTS\n"), 0o644); err != nil {
		t.Fatalf("write base: %v", err)
	}
	envelope := signTestBundle(
		t, signer, 1, []testCA{activeCA}, nil, now.Add(-time.Minute), now.Add(time.Hour))
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(envelope)
	}))
	defer server.Close()
	installer := Installer{
		StateDir:         stateDir,
		SystemBundleFile: systemPath,
		BaseBundleFile:   basePath,
		Pins:             []string{signer.pin},
		Now:              func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("Install: %v", err)
	}
	combined := filepath.Join(t.TempDir(), "browser-store.pem")
	data, err := os.ReadFile(systemPath)
	if err != nil {
		t.Fatalf("read system bundle: %v", err)
	}
	if err := os.WriteFile(combined, append(data, []byte(otherCA.pem)...), 0o644); err != nil {
		t.Fatalf("write combined store: %v", err)
	}
	pair, _ := newTestLeaf(
		t, otherCA, otherCA.key, "demo.dir", now.Add(-time.Minute), now.Add(time.Hour))
	address := startTLSServer(t, pair)

	if _, err := VerifyBrowserTrust(context.Background(), BrowserVerifyOptions{
		Name:     "demo.dir",
		Address:  address,
		CAFile:   combined,
		StateDir: stateDir,
		Now:      func() time.Time { return now },
	}); err == nil {
		t.Fatal("VerifyBrowserTrust accepted a leaf from a CA outside the active bundle")
	}
}

func TestVerifyBrowserTrustRejectsInvalidInput(t *testing.T) {
	now := time.Now().UTC()
	ca := newTestCA(t, "ca-1", now)
	caFile := filepath.Join(t.TempDir(), "ca.pem")
	if err := os.WriteFile(caFile, []byte(ca.pem), 0o644); err != nil {
		t.Fatalf("write CA file: %v", err)
	}
	privateFile := filepath.Join(t.TempDir(), "private.pem")
	privatePEM := "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n"
	if err := os.WriteFile(privateFile, []byte(privatePEM), 0o644); err != nil {
		t.Fatalf("write private file: %v", err)
	}
	cases := []struct {
		name    string
		options BrowserVerifyOptions
	}{
		{
			name:    "missing name",
			options: BrowserVerifyOptions{Address: "127.0.0.1:443", CAFile: caFile},
		},
		{
			name:    "non .dir name",
			options: BrowserVerifyOptions{Name: "demo.example", Address: "127.0.0.1:443", CAFile: caFile},
		},
		{
			name:    "invalid address",
			options: BrowserVerifyOptions{Name: "demo.dir", Address: "demo.dir", CAFile: caFile},
		},
		{
			name:    "missing CA file",
			options: BrowserVerifyOptions{Name: "demo.dir", Address: "127.0.0.1:443", CAFile: ""},
		},
		{
			name:    "private key in CA file",
			options: BrowserVerifyOptions{Name: "demo.dir", Address: "127.0.0.1:443", CAFile: privateFile},
		},
		{
			name: "missing state",
			options: BrowserVerifyOptions{
				Name:     "demo.dir",
				Address:  "127.0.0.1:443",
				CAFile:   caFile,
				StateDir: t.TempDir(),
				Now:      func() time.Time { return now },
			},
		},
	}
	for _, testCase := range cases {
		t.Run(testCase.name, func(t *testing.T) {
			if _, err := VerifyBrowserTrust(context.Background(), testCase.options); err == nil {
				t.Fatalf("VerifyBrowserTrust accepted invalid input: %+v", testCase.options)
			}
		})
	}
}
