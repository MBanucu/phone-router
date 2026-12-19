package main

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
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

	"github.com/MBanucu/phone-router/agent/trustbundle"
)

type cliTestSigner struct {
	key  *ecdsa.PrivateKey
	pin  string
	spki []byte
}

type cliTestPayload struct {
	Generation            int64           `json:"generation"`
	SignerKeyID           string          `json:"signerKeyId"`
	IssuedAt              string          `json:"issuedAt"`
	NotBefore             string          `json:"notBefore"`
	ExpiresAt             string          `json:"expiresAt"`
	CAs                   []cliTestCASpec `json:"cas"`
	RevokedCaFingerprints []string        `json:"revokedCaFingerprints"`
}

type cliTestCASpec struct {
	ID             string `json:"id"`
	Fingerprint    string `json:"fingerprint"`
	CertificatePEM string `json:"certificatePem"`
}

type cliTestEnvelope struct {
	Schema string `json:"schema"`
	Signer struct {
		Algorithm     string `json:"algorithm"`
		PublicKeySpki string `json:"publicKeySpki"`
	} `json:"signer"`
	Payload   string `json:"payload"`
	Signature string `json:"signature"`
}

func newCLITestSigner(t *testing.T) cliTestSigner {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate signer: %v", err)
	}
	spki, err := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if err != nil {
		t.Fatalf("marshal signer key: %v", err)
	}
	digest := sha256.Sum256(spki)
	return cliTestSigner{
		key:  key,
		pin:  "sha256:" + hex.EncodeToString(digest[:]),
		spki: spki,
	}
}

func newCLITestCA(t *testing.T, name string, now time.Time) (string, string) {
	t.Helper()
	caPEM, fingerprint, _ := newCLITestCAWithKey(t, name, now)
	return caPEM, fingerprint
}

func newCLITestCAWithKey(t *testing.T, name string, now time.Time) (string, string, *ecdsa.PrivateKey) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate CA key: %v", err)
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		t.Fatalf("generate serial: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber:          serial,
		Subject:               pkix.Name{CommonName: name},
		NotBefore:             now.Add(-time.Minute),
		NotAfter:              now.Add(time.Hour),
		KeyUsage:              x509.KeyUsageCertSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create CA: %v", err)
	}
	digest := sha256.Sum256(der)
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})),
		"sha256:" + hex.EncodeToString(digest[:]),
		key
}

func newCLITestLeaf(
	t *testing.T,
	caPEM string,
	caKey *ecdsa.PrivateKey,
	name string,
	now time.Time,
) ([]byte, []byte) {
	t.Helper()
	leafKey, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate leaf key: %v", err)
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		t.Fatalf("generate serial: %v", err)
	}
	block, _ := pem.Decode([]byte(caPEM))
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
		NotBefore:             now.Add(-time.Minute),
		NotAfter:              now.Add(time.Hour),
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
	return pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}),
		pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: keyDER})
}

func startCLITLSServer(t *testing.T, certPEM, keyPEM []byte) string {
	t.Helper()
	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		t.Fatalf("load leaf keypair: %v", err)
	}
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

func signCLITestBundle(t *testing.T, signer cliTestSigner, now time.Time, caPEM, fingerprint string) []byte {
	t.Helper()
	notBefore := now.Add(-30 * time.Second).UTC().Format("2006-01-02T15:04:05Z")
	payload := cliTestPayload{
		Generation:  1,
		SignerKeyID: signer.pin,
		IssuedAt:    notBefore,
		NotBefore:   notBefore,
		ExpiresAt:   now.Add(time.Hour).UTC().Format("2006-01-02T15:04:05Z"),
		CAs: []cliTestCASpec{{
			ID:             "ca-1",
			Fingerprint:    fingerprint,
			CertificatePEM: caPEM,
		}},
		RevokedCaFingerprints: []string{},
	}
	payloadBytes, err := json.Marshal(payload)
	if err != nil {
		t.Fatalf("marshal payload: %v", err)
	}
	digest := sha256.Sum256(append([]byte("phone-router.trust-bundle.v1\n"), payloadBytes...))
	signature, err := ecdsa.SignASN1(rand.Reader, signer.key, digest[:])
	if err != nil {
		t.Fatalf("sign payload: %v", err)
	}
	var envelope cliTestEnvelope
	envelope.Schema = "phone-router.trust-bundle.v1"
	envelope.Signer.Algorithm = "ES256"
	envelope.Signer.PublicKeySpki = base64.RawURLEncoding.EncodeToString(signer.spki)
	envelope.Payload = base64.RawURLEncoding.EncodeToString(payloadBytes)
	envelope.Signature = base64.RawURLEncoding.EncodeToString(signature)
	rendered, err := json.Marshal(envelope)
	if err != nil {
		t.Fatalf("marshal envelope: %v", err)
	}
	return rendered
}

func TestRunTrustInstallFetchesVerifiesAndWritesActiveCA(t *testing.T) {
	now := time.Now().UTC()
	signer := newCLITestSigner(t)
	caPEM, caFingerprint := newCLITestCA(t, "ca-1", now)
	envelope := signCLITestBundle(t, signer, now, caPEM, caFingerprint)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/_trust/bundle" {
			http.NotFound(w, r)
			return
		}
		_, _ = w.Write(envelope)
	}))
	defer server.Close()
	dir := t.TempDir()
	configPath := filepath.Join(dir, "agent.json")
	config := `{"directoryUrl":"` + server.URL + `","trust":{"bootstrapPins":["` + signer.pin + `"]}}`
	if err := os.WriteFile(configPath, []byte(config), 0o600); err != nil {
		t.Fatalf("write config: %v", err)
	}
	basePath := filepath.Join(dir, "base.pem")
	if err := os.WriteFile(basePath, []byte("BASE\n"), 0o644); err != nil {
		t.Fatalf("write base bundle: %v", err)
	}
	stateDir := filepath.Join(dir, "state")
	systemPath := filepath.Join(stateDir, "ca-certificates.crt")
	var stdout, stderr bytes.Buffer

	code := run(
		[]string{
			"--config", configPath,
			"trust", "install",
			"--state-dir", stateDir,
			"--base-bundle", basePath,
			"--system-bundle", systemPath,
		},
		tokenEnv,
		&stdout,
		&stderr,
	)
	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if strings.Contains(stdout.String(), "PRIVATE KEY") {
		t.Fatalf("trust output leaked private key material: %s", stdout.String())
	}
	if !strings.Contains(stdout.String(), "trust bundle generation=1") {
		t.Fatalf("trust output = %q, want generation summary", stdout.String())
	}
	activePEM, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file: %v", err)
	}
	if !strings.Contains(string(activePEM), caPEM) {
		t.Fatalf("active CA file does not contain CA certificate: %s", activePEM)
	}
	combined, err := os.ReadFile(systemPath)
	if err != nil {
		t.Fatalf("read system bundle: %v", err)
	}
	if !strings.HasPrefix(string(combined), "BASE\n") || !strings.Contains(string(combined), caPEM) {
		t.Fatalf("system bundle = %q, want base and CA", combined)
	}
}

func TestRunTrustInstallRejectsUnpinnedBundleAndKeepsActiveCA(t *testing.T) {
	now := time.Now().UTC()
	signer := newCLITestSigner(t)
	other := newCLITestSigner(t)
	caPEM, caFingerprint := newCLITestCA(t, "ca-1", now)
	current := signCLITestBundle(t, signer, now, caPEM, caFingerprint)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(current)
	}))
	defer server.Close()
	dir := t.TempDir()
	configPath := filepath.Join(dir, "agent.json")
	config := `{"directoryUrl":"` + server.URL + `","trust":{"bootstrapPins":["` + signer.pin + `"]}}`
	if err := os.WriteFile(configPath, []byte(config), 0o600); err != nil {
		t.Fatalf("write config: %v", err)
	}
	stateDir := filepath.Join(dir, "state")
	var stdout, stderr bytes.Buffer
	if code := run(
		[]string{"--config", configPath, "trust", "install", "--state-dir", stateDir},
		tokenEnv,
		&stdout,
		&stderr,
	); code != 0 {
		t.Fatalf("seed run exit code = %d; stderr: %s", code, stderr.String())
	}
	activeBefore, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file: %v", err)
	}

	current = signCLITestBundle(t, other, now, caPEM, caFingerprint)
	stdout.Reset()
	stderr.Reset()
	code := run(
		[]string{"--config", configPath, "trust", "install", "--state-dir", stateDir},
		tokenEnv,
		&stdout,
		&stderr,
	)
	if code != exitError {
		t.Fatalf("unpinned run exit code = %d, want %d; stderr: %s", code, exitError, stderr.String())
	}
	if stderr.Len() == 0 {
		t.Fatal("unpinned run printed no error")
	}
	activeAfter, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file after rejection: %v", err)
	}
	if !bytes.Equal(activeBefore, activeAfter) {
		t.Fatal("rejected bundle modified the active CA set")
	}
}

func TestRunTrustSignPublishesVerifiableBundleAcrossRotationAndRevocation(t *testing.T) {
	dir := t.TempDir()
	caDir := filepath.Join(dir, "ca")
	keyFile := filepath.Join(dir, "signer-key.pem")
	bundleFile := filepath.Join(dir, "trust-bundle.json")
	var stdout, stderr bytes.Buffer
	if code := run([]string{"ca", "bundle", "--dir", caDir}, tokenEnv, &stdout, &stderr); code != 0 {
		t.Fatalf("ca bundle exit code = %d; stderr: %s", code, stderr.String())
	}

	sign := func() string {
		t.Helper()
		stdout.Reset()
		stderr.Reset()
		code := run(
			[]string{
				"trust", "sign",
				"--ca-dir", caDir,
				"--signer-key", keyFile,
				"--bundle-file", bundleFile,
			},
			tokenEnv,
			&stdout,
			&stderr,
		)
		if code != 0 {
			t.Fatalf("trust sign exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
		if strings.Contains(stdout.String(), "PRIVATE KEY") ||
			strings.Contains(stderr.String(), "PRIVATE KEY") {
			t.Fatalf("trust sign output leaked private key material: %s%s", stdout.String(), stderr.String())
		}
		return stdout.String()
	}

	output := sign()
	if !strings.Contains(output, "trust signed generation=1") ||
		!strings.Contains(output, "pin=sha256:") ||
		!strings.Contains(output, "cas=1") {
		t.Fatalf("trust sign output = %q, want generation, pin and CA count", output)
	}
	key, err := trustbundle.LoadOrCreateSigningKey(keyFile)
	if err != nil {
		t.Fatalf("load signing key: %v", err)
	}
	verifyPublished := func(wantGeneration int64, wantCAs, wantRevoked int) trustbundle.Bundle {
		t.Helper()
		envelope, err := os.ReadFile(bundleFile)
		if err != nil {
			t.Fatalf("read published bundle: %v", err)
		}
		verified, err := trustbundle.Verify(envelope, []string{key.Pin()}, time.Now())
		if err != nil {
			t.Fatalf("verify published bundle: %v", err)
		}
		if verified.Generation != wantGeneration || len(verified.CAs) != wantCAs ||
			len(verified.RevokedCaFingerprints) != wantRevoked {
			t.Fatalf("verified bundle generation=%d cas=%d revoked=%d, want %d/%d/%d",
				verified.Generation, len(verified.CAs), len(verified.RevokedCaFingerprints),
				wantGeneration, wantCAs, wantRevoked)
		}
		return verified
	}
	first := verifyPublished(1, 1, 0)
	oldFingerprint := first.CAs[0].Fingerprint

	if code := run([]string{"ca", "rotate", "--dir", caDir}, tokenEnv, &stdout, &stderr); code != 0 {
		t.Fatalf("ca rotate exit code = %d; stderr: %s", code, stderr.String())
	}
	output = sign()
	if !strings.Contains(output, "trust signed generation=2") ||
		!strings.Contains(output, "cas=2") {
		t.Fatalf("overlap sign output = %q, want generation 2 with two CAs", output)
	}
	verifyPublished(2, 2, 0)

	stdout.Reset()
	stderr.Reset()
	if code := run(
		[]string{"ca", "revoke", "--dir", caDir, "--id", "dir-local-ca-1"},
		tokenEnv,
		&stdout,
		&stderr,
	); code != 0 {
		t.Fatalf("ca revoke exit code = %d; stderr: %s", code, stderr.String())
	}
	output = sign()
	if !strings.Contains(output, "trust signed generation=3") ||
		!strings.Contains(output, "cas=1") ||
		!strings.Contains(output, "revoked=1") {
		t.Fatalf("revocation sign output = %q, want generation 3 with one CA and one revoked", output)
	}
	revoked := verifyPublished(3, 1, 1)
	if revoked.RevokedCaFingerprints[0] != oldFingerprint {
		t.Fatalf("revoked fingerprint = %s, want %s",
			revoked.RevokedCaFingerprints[0], oldFingerprint)
	}
	keyInfo, err := os.Stat(keyFile)
	if err != nil {
		t.Fatalf("stat signing key: %v", err)
	}
	if keyInfo.Mode().Perm() != 0o600 {
		t.Fatalf("signing key mode = %04o, want 0600", keyInfo.Mode().Perm())
	}
}

func TestRunTrustSignRequiresFlags(t *testing.T) {
	var stdout, stderr bytes.Buffer
	code := run([]string{"trust", "sign", "--ca-dir", t.TempDir()}, tokenEnv, &stdout, &stderr)
	if code != 2 {
		t.Fatalf("run exit code = %d, want 2; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
}

func TestRunTrustInstallRequiresStateDir(t *testing.T) {
	var stdout, stderr bytes.Buffer
	code := run([]string{"trust", "install"}, tokenEnv, &stdout, &stderr)
	if code != exitUsage {
		t.Fatalf("exit code = %d, want %d", code, exitUsage)
	}
}

func TestRunTrustVerifyVerifiesInstalledBundleForDemoDir(t *testing.T) {
	now := time.Now().UTC()
	signer := newCLITestSigner(t)
	caPEM, caFingerprint, caKey := newCLITestCAWithKey(t, "ca-1", now)
	envelope := signCLITestBundle(t, signer, now, caPEM, caFingerprint)
	bundleServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/_trust/bundle" {
			http.NotFound(w, r)
			return
		}
		_, _ = w.Write(envelope)
	}))
	defer bundleServer.Close()
	dir := t.TempDir()
	configPath := filepath.Join(dir, "agent.json")
	config := `{"directoryUrl":"` + bundleServer.URL + `","trust":{"bootstrapPins":["` + signer.pin + `"]}}`
	if err := os.WriteFile(configPath, []byte(config), 0o600); err != nil {
		t.Fatalf("write config: %v", err)
	}
	basePath := filepath.Join(dir, "base.pem")
	if err := os.WriteFile(basePath, []byte("BASE\n"), 0o644); err != nil {
		t.Fatalf("write base bundle: %v", err)
	}
	stateDir := filepath.Join(dir, "state")
	systemPath := filepath.Join(stateDir, "ca-certificates.crt")
	var stdout, stderr bytes.Buffer
	code := run(
		[]string{
			"--config", configPath,
			"trust", "install",
			"--state-dir", stateDir,
			"--base-bundle", basePath,
			"--system-bundle", systemPath,
		},
		tokenEnv,
		&stdout,
		&stderr,
	)
	if code != exitOK {
		t.Fatalf("trust install exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	certPEM, keyPEM := newCLITestLeaf(t, caPEM, caKey, "demo.dir", now)
	address := startCLITLSServer(t, certPEM, keyPEM)

	stdout.Reset()
	stderr.Reset()
	code = run(
		[]string{
			"trust", "verify",
			"--name", "demo.dir",
			"--connect", address,
			"--ca-file", systemPath,
			"--state-dir", stateDir,
		},
		tokenEnv,
		&stdout,
		&stderr,
	)
	if code != exitOK {
		t.Fatalf("trust verify exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if !strings.Contains(stdout.String(), "browser trust verified name=demo.dir") {
		t.Fatalf("trust verify output = %q, want verified summary", stdout.String())
	}
	if strings.Contains(stdout.String(), "PRIVATE KEY") {
		t.Fatalf("trust verify output leaked private key material: %s", stdout.String())
	}

	stdout.Reset()
	stderr.Reset()
	code = run(
		[]string{
			"trust", "verify",
			"--name", "other.dir",
			"--connect", address,
			"--ca-file", systemPath,
			"--state-dir", stateDir,
		},
		tokenEnv,
		&stdout,
		&stderr,
	)
	if code != exitError {
		t.Fatalf("hostname mismatch exit code = %d, want %d", code, exitError)
	}
	if stderr.Len() == 0 {
		t.Fatal("hostname mismatch printed no error")
	}
}

func TestRunTrustVerifyRejectsUntrustedCertificate(t *testing.T) {
	now := time.Now().UTC()
	caPEM, _ := newCLITestCA(t, "ca-1", now)
	untrustedCA, _, untrustedKey := newCLITestCAWithKey(t, "ca-2", now)
	caFile := filepath.Join(t.TempDir(), "ca.pem")
	if err := os.WriteFile(caFile, []byte(caPEM), 0o644); err != nil {
		t.Fatalf("write CA file: %v", err)
	}
	certPEM, keyPEM := newCLITestLeaf(t, untrustedCA, untrustedKey, "demo.dir", now)
	address := startCLITLSServer(t, certPEM, keyPEM)
	var stdout, stderr bytes.Buffer
	code := run(
		[]string{
			"trust", "verify",
			"--name", "demo.dir",
			"--connect", address,
			"--ca-file", caFile,
		},
		tokenEnv,
		&stdout,
		&stderr,
	)
	if code != exitError {
		t.Fatalf("untrusted certificate exit code = %d, want %d; stdout: %s", code, exitError, stdout.String())
	}
	if stderr.Len() == 0 {
		t.Fatal("untrusted certificate printed no error")
	}
}

func TestRunTrustVerifyRequiresName(t *testing.T) {
	var stdout, stderr bytes.Buffer
	code := run([]string{"trust", "verify"}, tokenEnv, &stdout, &stderr)
	if code != exitUsage {
		t.Fatalf("exit code = %d, want %d", code, exitUsage)
	}
}
