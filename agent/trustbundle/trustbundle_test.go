package trustbundle

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"math/big"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

const testTimestampLayout = "2006-01-02T15:04:05Z"

type testSigner struct {
	key  *ecdsa.PrivateKey
	pin  string
	spki []byte
}

type testCA struct {
	id          string
	fingerprint string
	pem         string
	key         *ecdsa.PrivateKey
}

type testBundlePayload struct {
	Generation            int64          `json:"generation"`
	SignerKeyID           string         `json:"signerKeyId"`
	IssuedAt              string         `json:"issuedAt"`
	NotBefore             string         `json:"notBefore"`
	ExpiresAt             string         `json:"expiresAt"`
	CAs                   []testBundleCA `json:"cas"`
	RevokedCaFingerprints []string       `json:"revokedCaFingerprints"`
}

type testBundleCA struct {
	ID             string `json:"id"`
	Fingerprint    string `json:"fingerprint"`
	CertificatePEM string `json:"certificatePem"`
}

type testBundleSigner struct {
	Algorithm     string `json:"algorithm"`
	PublicKeySpki string `json:"publicKeySpki"`
}

type testBundleEnvelope struct {
	Schema    string           `json:"schema"`
	Signer    testBundleSigner `json:"signer"`
	Payload   string           `json:"payload"`
	Signature string           `json:"signature"`
}

func newTestSigner(t *testing.T) testSigner {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate signer key: %v", err)
	}
	spki, err := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if err != nil {
		t.Fatalf("marshal signer public key: %v", err)
	}
	return testSigner{key: key, pin: testFingerprint(spki), spki: spki}
}

func newTestCA(t *testing.T, id string, now time.Time) testCA {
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
		Subject:               pkix.Name{CommonName: id},
		NotBefore:             now.Add(-5 * time.Minute),
		NotAfter:              now.Add(10 * 365 * 24 * time.Hour),
		KeyUsage:              x509.KeyUsageCertSign | x509.KeyUsageCRLSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create CA certificate: %v", err)
	}
	certPEM := string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}))
	return testCA{id: id, fingerprint: testFingerprint(der), pem: certPEM, key: key}
}

func signTestBundle(
	t *testing.T,
	signer testSigner,
	generation int64,
	cas []testCA,
	revoked []string,
	notBefore, expiresAt time.Time,
) []byte {
	t.Helper()
	payload := testBundlePayload{
		Generation:            generation,
		SignerKeyID:           signer.pin,
		IssuedAt:              notBefore.UTC().Format(testTimestampLayout),
		NotBefore:             notBefore.UTC().Format(testTimestampLayout),
		ExpiresAt:             expiresAt.UTC().Format(testTimestampLayout),
		CAs:                   make([]testBundleCA, 0, len(cas)),
		RevokedCaFingerprints: append([]string{}, revoked...),
	}
	for _, ca := range cas {
		payload.CAs = append(payload.CAs, testBundleCA{
			ID:             ca.id,
			Fingerprint:    ca.fingerprint,
			CertificatePEM: ca.pem,
		})
	}
	payloadBytes, err := json.Marshal(payload)
	if err != nil {
		t.Fatalf("marshal payload: %v", err)
	}
	digest := sha256.Sum256(append([]byte(Schema+"\n"), payloadBytes...))
	signature, err := ecdsa.SignASN1(rand.Reader, signer.key, digest[:])
	if err != nil {
		t.Fatalf("sign payload: %v", err)
	}
	envelope := testBundleEnvelope{
		Schema: Schema,
		Signer: testBundleSigner{
			Algorithm:     "ES256",
			PublicKeySpki: base64.RawURLEncoding.EncodeToString(signer.spki),
		},
		Payload:   base64.RawURLEncoding.EncodeToString(payloadBytes),
		Signature: base64.RawURLEncoding.EncodeToString(signature),
	}
	rendered, err := json.Marshal(envelope)
	if err != nil {
		t.Fatalf("marshal envelope: %v", err)
	}
	return rendered
}

func testFingerprint(data []byte) string {
	digest := sha256.Sum256(data)
	return "sha256:" + hex.EncodeToString(digest[:])
}

func TestVerifyAcceptsSignedBundleWithPinnedKey(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	envelope := signTestBundle(
		t,
		signer,
		7,
		[]testCA{ca},
		nil,
		now.Add(-time.Minute),
		now.Add(23*time.Hour),
	)

	bundle, err := Verify(envelope, []string{signer.pin}, now)
	if err != nil {
		t.Fatalf("Verify: %v", err)
	}
	if bundle.Generation != 7 {
		t.Fatalf("generation = %d, want 7", bundle.Generation)
	}
	if len(bundle.CAs) != 1 || bundle.CAs[0].Fingerprint != ca.fingerprint {
		t.Fatalf("CAs = %+v, want fingerprint %s", bundle.CAs, ca.fingerprint)
	}
}

func TestVerifyRejectsWrongBootstrapPin(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	other := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	envelope := signTestBundle(
		t,
		signer,
		1,
		[]testCA{ca},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)

	if _, err := Verify(envelope, []string{other.pin}, now); err == nil {
		t.Fatal("Verify accepted a bundle signed by an unpinned key")
	}
}

func TestVerifyRejectsTamperedPayload(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	envelope := signTestBundle(
		t,
		signer,
		1,
		[]testCA{ca},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	var parsed map[string]any
	if err := json.Unmarshal(envelope, &parsed); err != nil {
		t.Fatalf("unmarshal envelope: %v", err)
	}
	payload, err := base64.RawURLEncoding.DecodeString(parsed["payload"].(string))
	if err != nil {
		t.Fatalf("decode payload: %v", err)
	}
	payload = bytes.Replace(payload, []byte(`"generation":1`), []byte(`"generation":2`), 1)
	parsed["payload"] = base64.RawURLEncoding.EncodeToString(payload)
	tampered, err := json.Marshal(parsed)
	if err != nil {
		t.Fatalf("marshal tampered envelope: %v", err)
	}

	if _, err := Verify(tampered, []string{signer.pin}, now); err == nil {
		t.Fatal("Verify accepted a bundle with a tampered payload")
	}
}

func TestVerifyRejectsExpiredBundle(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	envelope := signTestBundle(
		t,
		signer,
		1,
		[]testCA{ca},
		nil,
		now.Add(-2*time.Hour),
		now.Add(-time.Minute),
	)

	if _, err := Verify(envelope, []string{signer.pin}, now); err == nil {
		t.Fatal("Verify accepted an expired bundle")
	}
}

func TestVerifyRejectsPrivateKeyMaterial(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	ca.pem += "-----BEGIN EC PRIVATE KEY-----\nsecret\n-----END EC PRIVATE KEY-----\n"
	envelope := signTestBundle(
		t,
		signer,
		1,
		[]testCA{ca},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)

	if _, err := Verify(envelope, []string{signer.pin}, now); err == nil {
		t.Fatal("Verify accepted a bundle containing private key material")
	}
}

func TestVerifyRejectsRevokedActiveCA(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	envelope := signTestBundle(
		t,
		signer,
		2,
		[]testCA{ca},
		[]string{ca.fingerprint},
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)

	if _, err := Verify(envelope, []string{signer.pin}, now); err == nil {
		t.Fatal("Verify accepted an active CA that is also revoked")
	}
}

func TestVerifyRejectsUnknownPayloadField(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	envelope := signTestBundle(
		t,
		signer,
		1,
		[]testCA{ca},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	var parsed testBundleEnvelope
	if err := json.Unmarshal(envelope, &parsed); err != nil {
		t.Fatalf("unmarshal envelope: %v", err)
	}
	payload, err := base64.RawURLEncoding.DecodeString(parsed.Payload)
	if err != nil {
		t.Fatalf("decode payload: %v", err)
	}
	payload = bytes.Replace(payload, []byte("}"), []byte(`,"extra":true}`), 1)
	parsed.Payload = base64.RawURLEncoding.EncodeToString(payload)
	digest := sha256.Sum256(append([]byte(Schema+"\n"), payload...))
	signature, err := ecdsa.SignASN1(rand.Reader, signer.key, digest[:])
	if err != nil {
		t.Fatalf("re-sign payload: %v", err)
	}
	parsed.Signature = base64.RawURLEncoding.EncodeToString(signature)
	tampered, err := json.Marshal(parsed)
	if err != nil {
		t.Fatalf("marshal tampered envelope: %v", err)
	}

	if _, err := Verify(tampered, []string{signer.pin}, now); err == nil {
		t.Fatal("Verify accepted a payload with an unknown field")
	}
}

func TestInstallFetchesVerifiesAndReplacesActiveCAs(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca1 := newTestCA(t, "ca-1", now)
	ca2 := newTestCA(t, "ca-2", now)
	stateDir := t.TempDir()
	baseBundle := filepath.Join(t.TempDir(), "base.pem")
	systemBundle := filepath.Join(stateDir, "ca-certificates.crt")
	if err := os.WriteFile(baseBundle, []byte("BASE-ROOTS\n"), 0o644); err != nil {
		t.Fatalf("write base bundle: %v", err)
	}

	firstEnvelope := signTestBundle(
		t,
		signer,
		1,
		[]testCA{ca1},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write(firstEnvelope)
	}))
	defer server.Close()

	installer := Installer{
		StateDir:         stateDir,
		SystemBundleFile: systemBundle,
		BaseBundleFile:   baseBundle,
		Pins:             []string{signer.pin},
		Now:              func() time.Time { return now },
	}
	result, err := installer.Run(context.Background(), server.URL+"/_trust/bundle")
	if err != nil {
		t.Fatalf("first Install: %v", err)
	}
	if !result.Changed || result.Generation != 1 {
		t.Fatalf("first result = %+v, want changed generation 1", result)
	}
	activePEM, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file: %v", err)
	}
	if !strings.Contains(string(activePEM), ca1.pem) {
		t.Fatalf("active CA file does not contain ca-1: %s", activePEM)
	}
	combined, err := os.ReadFile(systemBundle)
	if err != nil {
		t.Fatalf("read system bundle: %v", err)
	}
	if !strings.HasPrefix(string(combined), "BASE-ROOTS\n") ||
		!strings.Contains(string(combined), ca1.pem) {
		t.Fatalf("system bundle = %q, want base roots and ca-1", combined)
	}
	stateInfo, err := os.Stat(filepath.Join(stateDir, "state.json"))
	if err != nil {
		t.Fatalf("stat state file: %v", err)
	}
	if stateInfo.Mode().Perm() != 0o600 {
		t.Fatalf("state file mode = %04o, want 0600", stateInfo.Mode().Perm())
	}

	secondEnvelope := signTestBundle(
		t,
		signer,
		2,
		[]testCA{ca2},
		[]string{ca1.fingerprint},
		now.Add(30*time.Minute),
		now.Add(2*time.Hour),
	)
	firstEnvelope = secondEnvelope
	later := now.Add(time.Hour)
	installer.Now = func() time.Time { return later }
	result, err = installer.Run(context.Background(), server.URL+"/_trust/bundle")
	if err != nil {
		t.Fatalf("second Install: %v", err)
	}
	if !result.Changed || result.Generation != 2 {
		t.Fatalf("second result = %+v, want changed generation 2", result)
	}
	activePEM, err = os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read updated active CA file: %v", err)
	}
	if strings.Contains(string(activePEM), ca1.pem) {
		t.Fatalf("updated active CA file still contains revoked ca-1: %s", activePEM)
	}
	if !strings.Contains(string(activePEM), ca2.pem) {
		t.Fatalf("updated active CA file does not contain ca-2: %s", activePEM)
	}
	combined, err = os.ReadFile(systemBundle)
	if err != nil {
		t.Fatalf("read updated system bundle: %v", err)
	}
	if strings.Contains(string(combined), ca1.pem) ||
		!strings.Contains(string(combined), ca2.pem) {
		t.Fatalf("updated system bundle did not replace revoked ca-1 with ca-2: %s", combined)
	}
}

func TestInstallRejectsRollbackAndKeepsPreviousActiveSet(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca1 := newTestCA(t, "ca-1", now)
	ca2 := newTestCA(t, "ca-2", now)
	stateDir := t.TempDir()
	current := signTestBundle(
		t,
		signer,
		2,
		[]testCA{ca2},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(current)
	}))
	defer server.Close()
	installer := Installer{
		StateDir: stateDir,
		Pins:     []string{signer.pin},
		Now:      func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("seed Install: %v", err)
	}
	activeBefore, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file: %v", err)
	}

	current = signTestBundle(
		t,
		signer,
		1,
		[]testCA{ca1},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err == nil {
		t.Fatal("Install accepted a rolled-back generation")
	}
	activeAfter, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file after rollback: %v", err)
	}
	if !bytes.Equal(activeBefore, activeAfter) {
		t.Fatal("rollback failure modified the active CA set")
	}
}

func TestInstallTreatsIdenticalReplayAsNoOp(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	stateDir := t.TempDir()
	envelope := signTestBundle(
		t,
		signer,
		4,
		[]testCA{ca},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(envelope)
	}))
	defer server.Close()
	installer := Installer{
		StateDir: stateDir,
		Pins:     []string{signer.pin},
		Now:      func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("first Install: %v", err)
	}
	activeBefore, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file: %v", err)
	}
	result, err := installer.Run(context.Background(), server.URL+"/_trust/bundle")
	if err != nil {
		t.Fatalf("replay Install: %v", err)
	}
	if result.Changed {
		t.Fatal("identical replay reported changed=true")
	}
	activeAfter, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file after replay: %v", err)
	}
	if !bytes.Equal(activeBefore, activeAfter) {
		t.Fatal("identical replay rewrote the active CA set")
	}
}

func TestInstallRejectsResurrectingRevokedCA(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca1 := newTestCA(t, "ca-1", now)
	ca2 := newTestCA(t, "ca-2", now)
	stateDir := t.TempDir()
	current := signTestBundle(
		t,
		signer,
		2,
		[]testCA{ca2},
		[]string{ca1.fingerprint},
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(current)
	}))
	defer server.Close()
	installer := Installer{
		StateDir: stateDir,
		Pins:     []string{signer.pin},
		Now:      func() time.Time { return now },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("seed Install: %v", err)
	}
	activeBefore, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file: %v", err)
	}

	current = signTestBundle(
		t,
		signer,
		3,
		[]testCA{ca1},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err == nil {
		t.Fatal("Install accepted a revoked CA fingerprint again")
	}
	activeAfter, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file after resurrection attempt: %v", err)
	}
	if !bytes.Equal(activeBefore, activeAfter) {
		t.Fatal("resurrection failure modified the active CA set")
	}
}

func TestInstallFailsClosedWhenRefreshFailsAfterExpiry(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	signer := newTestSigner(t)
	ca := newTestCA(t, "ca-1", now)
	stateDir := t.TempDir()
	baseBundle := filepath.Join(t.TempDir(), "base.pem")
	systemBundle := filepath.Join(stateDir, "ca-certificates.crt")
	if err := os.WriteFile(baseBundle, []byte("BASE-ROOTS\n"), 0o644); err != nil {
		t.Fatalf("write base bundle: %v", err)
	}
	envelope := signTestBundle(
		t,
		signer,
		1,
		[]testCA{ca},
		nil,
		now.Add(-time.Minute),
		now.Add(time.Hour),
	)
	currentTime := now
	status := http.StatusOK
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if status != http.StatusOK {
			w.WriteHeader(status)
			return
		}
		_, _ = w.Write(envelope)
	}))
	defer server.Close()
	installer := Installer{
		StateDir:         stateDir,
		SystemBundleFile: systemBundle,
		BaseBundleFile:   baseBundle,
		Pins:             []string{signer.pin},
		Now:              func() time.Time { return currentTime },
	}
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err != nil {
		t.Fatalf("seed Install: %v", err)
	}

	currentTime = now.Add(2 * time.Hour)
	status = http.StatusInternalServerError
	if _, err := installer.Run(context.Background(), server.URL+"/_trust/bundle"); err == nil {
		t.Fatal("Install succeeded when the refresh failed after expiry")
	}
	activePEM, err := os.ReadFile(filepath.Join(stateDir, "active-ca.pem"))
	if err != nil {
		t.Fatalf("read active CA file after expiry failure: %v", err)
	}
	if len(activePEM) != 0 {
		t.Fatalf("active CA file still contains certificates after expiry failure: %s", activePEM)
	}
	combined, err := os.ReadFile(systemBundle)
	if err != nil {
		t.Fatalf("read system bundle after expiry failure: %v", err)
	}
	if string(combined) != "BASE-ROOTS\n" {
		t.Fatalf("system bundle after expiry failure = %q, want base roots only", combined)
	}
}

func TestFetchRejectsRedirectAndOversizedBundle(t *testing.T) {
	redirectServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/other", http.StatusFound)
	}))
	defer redirectServer.Close()
	if _, err := Fetch(context.Background(), nil, redirectServer.URL+"/_trust/bundle"); err == nil {
		t.Fatal("Fetch followed a redirect")
	}

	largeServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(bytes.Repeat([]byte("x"), MaxEnvelopeBytes+1))
	}))
	defer largeServer.Close()
	if _, err := Fetch(context.Background(), nil, largeServer.URL+"/_trust/bundle"); err == nil {
		t.Fatal("Fetch accepted an oversized bundle")
	}
}
