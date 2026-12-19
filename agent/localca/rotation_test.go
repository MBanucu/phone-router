package localca

import (
	"bytes"
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"os"
	"path/filepath"
	"testing"
)

func parseAllCertificates(t *testing.T, data []byte) []*x509.Certificate {
	t.Helper()
	var certificates []*x509.Certificate
	rest := data
	for {
		block, remainder := pem.Decode(rest)
		if block == nil {
			break
		}
		if block.Type != "CERTIFICATE" {
			t.Fatalf("unexpected PEM block type %q", block.Type)
		}
		certificate, err := x509.ParseCertificate(block.Bytes)
		if err != nil {
			t.Fatalf("parse certificate: %v", err)
		}
		certificates = append(certificates, certificate)
		rest = remainder
	}
	if len(bytes.TrimSpace(rest)) != 0 {
		t.Fatalf("trailing PEM data: %q", rest)
	}
	return certificates
}

func verifiesAgainst(t *testing.T, certPath string, caPEM []byte) bool {
	t.Helper()
	certData, err := os.ReadFile(certPath)
	if err != nil {
		t.Fatalf("read leaf certificate: %v", err)
	}
	leaf := parseCertificatePEM(t, certData)
	roots := x509.NewCertPool()
	if !roots.AppendCertsFromPEM(caPEM) {
		t.Fatal("CA PEM is not a valid certificate pool")
	}
	_, err = leaf.Verify(x509.VerifyOptions{DNSName: leaf.DNSNames[0], Roots: roots})
	return err == nil
}

func TestRotateAddsOverlappingCAAndIssuesUnderNewCA(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}
	initial := authority.ActiveCAs()
	if len(initial) != 1 || initial[0].ID != "dir-local-ca-1" {
		t.Fatalf("initial active CAs = %+v, want dir-local-ca-1", initial)
	}
	oldLeaf, err := authority.Issue("old.dir")
	if err != nil {
		t.Fatalf("Issue old.dir: %v", err)
	}

	rotated, err := authority.Rotate()
	if err != nil {
		t.Fatalf("Rotate: %v", err)
	}
	if rotated.ID != "dir-local-ca-2" {
		t.Fatalf("rotated CA id = %q, want dir-local-ca-2", rotated.ID)
	}
	if rotated.Fingerprint == initial[0].Fingerprint {
		t.Fatal("rotated CA reused the old fingerprint")
	}

	active := authority.ActiveCAs()
	if len(active) != 2 || active[0].ID != "dir-local-ca-1" || active[1].ID != "dir-local-ca-2" {
		t.Fatalf("active CAs after rotation = %+v, want overlap of old and new", active)
	}
	bundle := authority.TrustBundlePEM()
	if bytes.Contains(bundle, []byte("PRIVATE KEY")) {
		t.Fatalf("trust bundle leaked private key material:\n%s", bundle)
	}
	if certificates := parseAllCertificates(t, bundle); len(certificates) != 2 {
		t.Fatalf("trust bundle certificates = %d, want 2 during overlap", len(certificates))
	}

	rotatedKeyPath := filepath.Join(dir, "ca-"+rotated.ID+"-key.pem")
	keyInfo, err := os.Stat(rotatedKeyPath)
	if err != nil {
		t.Fatalf("stat rotated CA key: %v", err)
	}
	if keyInfo.Mode().Perm() != 0o600 {
		t.Fatalf("rotated CA key mode = %04o, want 0600", keyInfo.Mode().Perm())
	}
	if _, err := os.Stat(filepath.Join(dir, caKeyFileName)); err != nil {
		t.Fatalf("old CA key disappeared during overlap: %v", err)
	}

	newLeaf, err := authority.Issue("new.dir")
	if err != nil {
		t.Fatalf("Issue new.dir: %v", err)
	}
	if !verifiesAgainst(t, newLeaf.CertPath, []byte(rotated.PEM)) {
		t.Fatal("new leaf does not verify against the rotated CA")
	}
	if verifiesAgainst(t, newLeaf.CertPath, []byte(initial[0].PEM)) {
		t.Fatal("new leaf still verifies against the old CA only")
	}
	if !verifiesAgainst(t, oldLeaf.CertPath, []byte(initial[0].PEM)) {
		t.Fatal("old leaf no longer verifies during CA overlap")
	}
	if !verifiesAgainst(t, oldLeaf.CertPath, bundle) || !verifiesAgainst(t, newLeaf.CertPath, bundle) {
		t.Fatal("overlap trust bundle does not verify old and new leaves")
	}

	reloaded, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("reload authority: %v", err)
	}
	if len(reloaded.ActiveCAs()) != 2 || len(reloaded.RevokedFingerprints()) != 0 {
		t.Fatalf("reloaded state active=%+v revoked=%+v, want both CAs active",
			reloaded.ActiveCAs(), reloaded.RevokedFingerprints())
	}
}

func TestRevokeAddsFingerprintDestroysOldKeyAndNeverReusesID(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}
	oldLeaf, err := authority.Issue("old.dir")
	if err != nil {
		t.Fatalf("Issue old.dir: %v", err)
	}
	rotated, err := authority.Rotate()
	if err != nil {
		t.Fatalf("Rotate: %v", err)
	}
	activeBefore := authority.ActiveCAs()
	oldCA := activeBefore[0]
	oldKeyPath := filepath.Join(dir, caKeyFileName)
	oldCertPath := filepath.Join(dir, caCertFileName)

	revoked, err := authority.Revoke(oldCA.ID)
	if err != nil {
		t.Fatalf("Revoke: %v", err)
	}
	if revoked.ID != oldCA.ID || revoked.Fingerprint != oldCA.Fingerprint {
		t.Fatalf("revoked CA = %+v, want old CA identity", revoked)
	}
	active := authority.ActiveCAs()
	if len(active) != 1 || active[0].ID != rotated.ID {
		t.Fatalf("active CAs after revoke = %+v, want only %s", active, rotated.ID)
	}
	revokedList := authority.RevokedFingerprints()
	if len(revokedList) != 1 || revokedList[0] != oldCA.Fingerprint {
		t.Fatalf("revoked fingerprints = %v, want [%s]", revokedList, oldCA.Fingerprint)
	}
	if _, err := os.Stat(oldKeyPath); !os.IsNotExist(err) {
		t.Fatalf("old CA private key still exists after revoke: %v", err)
	}
	if _, err := os.Stat(oldCertPath); !os.IsNotExist(err) {
		t.Fatalf("old CA certificate still exists after revoke: %v", err)
	}
	if _, err := os.Stat(filepath.Join(dir, "ca-"+rotated.ID+"-key.pem")); err != nil {
		t.Fatalf("active rotated CA key missing after revoke: %v", err)
	}

	bundle := authority.TrustBundlePEM()
	if verifiesAgainst(t, oldLeaf.CertPath, bundle) {
		t.Fatal("leaf under revoked CA still verifies against the active trust bundle")
	}
	if certificates := parseAllCertificates(t, bundle); len(certificates) != 1 {
		t.Fatalf("active trust bundle certificates = %d, want 1", len(certificates))
	}
	newLeaf, err := authority.Issue("new.dir")
	if err != nil {
		t.Fatalf("Issue new.dir: %v", err)
	}
	if !verifiesAgainst(t, newLeaf.CertPath, []byte(rotated.PEM)) {
		t.Fatal("new leaf does not verify against the remaining active CA")
	}

	reloaded, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("reload authority: %v", err)
	}
	if len(reloaded.ActiveCAs()) != 1 || reloaded.ActiveCAs()[0].ID != rotated.ID {
		t.Fatalf("reloaded active CAs = %+v, want %s", reloaded.ActiveCAs(), rotated.ID)
	}
	if len(reloaded.RevokedFingerprints()) != 1 ||
		reloaded.RevokedFingerprints()[0] != oldCA.Fingerprint {
		t.Fatalf("reloaded revoked fingerprints = %v", reloaded.RevokedFingerprints())
	}

	next, err := reloaded.Rotate()
	if err != nil {
		t.Fatalf("Rotate after revoke: %v", err)
	}
	if next.ID != "dir-local-ca-3" {
		t.Fatalf("next CA id = %q, want dir-local-ca-3 without reusing revoked ids", next.ID)
	}
	if _, err := reloaded.Revoke("dir-local-ca-999"); err == nil {
		t.Fatal("Revoke accepted an unknown CA id")
	}
}

func TestRevokeLastCARemovesAllActiveCAsAndIssueFailsClosed(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}
	only := authority.ActiveCAs()[0]
	if _, err := authority.Revoke(only.ID); err != nil {
		t.Fatalf("Revoke only CA: %v", err)
	}
	if len(authority.ActiveCAs()) != 0 {
		t.Fatalf("active CAs = %+v, want none after revoking the last CA", authority.ActiveCAs())
	}
	if len(authority.TrustBundlePEM()) != 0 {
		t.Fatalf("trust bundle still contains certificates: %s", authority.TrustBundlePEM())
	}
	if _, err := authority.Issue("demo.dir"); err == nil {
		t.Fatal("Issue succeeded without an active CA")
	}

	reloaded, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("reload authority with no active CAs: %v", err)
	}
	replacement, err := reloaded.Rotate()
	if err != nil {
		t.Fatalf("Rotate after revoking all CAs: %v", err)
	}
	if replacement.ID != "dir-local-ca-2" {
		t.Fatalf("replacement CA id = %q, want dir-local-ca-2", replacement.ID)
	}
	issued, err := reloaded.Issue("demo.dir")
	if err != nil {
		t.Fatalf("Issue with replacement CA: %v", err)
	}
	if !verifiesAgainst(t, issued.CertPath, reloaded.TrustBundlePEM()) {
		t.Fatal("issued leaf does not verify after replacement CA")
	}
}

func TestLoadOrCreateRejectsStateWithRevokedActiveCA(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}
	active := authority.ActiveCAs()[0]
	statePath := filepath.Join(dir, stateFileName)
	raw, err := os.ReadFile(statePath)
	if err != nil {
		t.Fatalf("read state: %v", err)
	}
	var document map[string]any
	if err := json.Unmarshal(raw, &document); err != nil {
		t.Fatalf("decode state: %v", err)
	}
	document["revokedCaFingerprints"] = []string{active.Fingerprint}
	tampered, err := json.Marshal(document)
	if err != nil {
		t.Fatalf("encode tampered state: %v", err)
	}
	if err := os.WriteFile(statePath, tampered, 0o600); err != nil {
		t.Fatalf("write tampered state: %v", err)
	}

	if _, err := LoadOrCreate(dir); err == nil {
		t.Fatal("LoadOrCreate accepted an active CA that is also revoked")
	}
}

func TestRotateRefusesMoreThanEightActiveCAs(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}
	for number := 2; number <= 8; number++ {
		if _, err := authority.Rotate(); err != nil {
			t.Fatalf("Rotate to CA %d: %v", number, err)
		}
	}
	if len(authority.ActiveCAs()) != 8 {
		t.Fatalf("active CAs = %d, want 8", len(authority.ActiveCAs()))
	}
	if _, err := authority.Rotate(); err == nil {
		t.Fatal("Rotate accepted a ninth active CA")
	}
}
