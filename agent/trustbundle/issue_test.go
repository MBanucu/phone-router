package trustbundle

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func bundleCA(ca testCA) CA {
	return CA{ID: ca.id, Fingerprint: ca.fingerprint, PEM: ca.pem}
}

func TestPublisherSignsVerifiableBundleWithMonotonicGeneration(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	ca := newTestCA(t, "ca-1", now)
	dir := t.TempDir()
	keyFile := filepath.Join(dir, "signer-key.pem")
	bundleFile := filepath.Join(dir, "trust-bundle.json")
	publisher := Publisher{
		SigningKeyFile: keyFile,
		BundleFile:     bundleFile,
		Now:            func() time.Time { return now },
	}

	first, err := publisher.Publish([]CA{bundleCA(ca)}, nil)
	if err != nil {
		t.Fatalf("first Publish: %v", err)
	}
	if first.Generation != 1 || first.ActiveCAs != 1 || first.RevokedCAs != 0 {
		t.Fatalf("first publication = %+v, want generation 1 with one CA", first)
	}
	if err := ValidatePin(first.SignerKeyID); err != nil {
		t.Fatalf("publication signer key id: %v", err)
	}
	keyInfo, err := os.Stat(keyFile)
	if err != nil {
		t.Fatalf("stat signing key: %v", err)
	}
	if keyInfo.Mode().Perm() != 0o600 {
		t.Fatalf("signing key mode = %04o, want 0600", keyInfo.Mode().Perm())
	}
	envelope, err := os.ReadFile(bundleFile)
	if err != nil {
		t.Fatalf("read published bundle: %v", err)
	}
	if strings.Contains(string(envelope), "PRIVATE KEY") {
		t.Fatalf("published bundle contains private key material:\n%s", envelope)
	}
	bundle, err := Verify(envelope, []string{first.SignerKeyID}, now)
	if err != nil {
		t.Fatalf("Verify published bundle: %v", err)
	}
	if bundle.Generation != 1 || len(bundle.CAs) != 1 || bundle.CAs[0].Fingerprint != ca.fingerprint {
		t.Fatalf("verified published bundle = %+v", bundle)
	}

	second, err := publisher.Publish([]CA{bundleCA(ca)}, nil)
	if err != nil {
		t.Fatalf("second Publish: %v", err)
	}
	if second.Generation != 2 {
		t.Fatalf("second generation = %d, want 2", second.Generation)
	}
	envelope, err = os.ReadFile(bundleFile)
	if err != nil {
		t.Fatalf("read republished bundle: %v", err)
	}
	if _, err := Verify(envelope, []string{second.SignerKeyID}, now); err != nil {
		t.Fatalf("Verify republished bundle: %v", err)
	}
}

func TestPublisherKeepsOverlapThenRevokesAndBlocksResurrection(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	ca1 := newTestCA(t, "ca-1", now)
	ca2 := newTestCA(t, "ca-2", now)
	dir := t.TempDir()
	bundleFile := filepath.Join(dir, "trust-bundle.json")
	publisher := Publisher{
		SigningKeyFile: filepath.Join(dir, "signer-key.pem"),
		BundleFile:     bundleFile,
		Now:            func() time.Time { return now },
	}

	if _, err := publisher.Publish([]CA{bundleCA(ca1)}, nil); err != nil {
		t.Fatalf("publish first CA: %v", err)
	}
	overlap, err := publisher.Publish([]CA{bundleCA(ca1), bundleCA(ca2)}, nil)
	if err != nil {
		t.Fatalf("publish overlap: %v", err)
	}
	envelope, err := os.ReadFile(bundleFile)
	if err != nil {
		t.Fatalf("read overlap bundle: %v", err)
	}
	verified, err := Verify(envelope, []string{overlap.SignerKeyID}, now)
	if err != nil {
		t.Fatalf("Verify overlap bundle: %v", err)
	}
	if verified.Generation != 2 || len(verified.CAs) != 2 {
		t.Fatalf("overlap bundle = %+v, want generation 2 with two CAs", verified)
	}

	revoked, err := publisher.Publish([]CA{bundleCA(ca2)}, []string{ca1.fingerprint})
	if err != nil {
		t.Fatalf("publish revocation: %v", err)
	}
	if revoked.Generation != 3 || revoked.ActiveCAs != 1 || revoked.RevokedCAs != 1 {
		t.Fatalf("revocation publication = %+v", revoked)
	}
	envelope, err = os.ReadFile(bundleFile)
	if err != nil {
		t.Fatalf("read revoked bundle: %v", err)
	}
	verified, err = Verify(envelope, []string{revoked.SignerKeyID}, now)
	if err != nil {
		t.Fatalf("Verify revoked bundle: %v", err)
	}
	if len(verified.CAs) != 1 || verified.CAs[0].Fingerprint != ca2.fingerprint {
		t.Fatalf("revoked bundle active CAs = %+v, want only ca-2", verified.CAs)
	}
	if len(verified.RevokedCaFingerprints) != 1 ||
		verified.RevokedCaFingerprints[0] != ca1.fingerprint {
		t.Fatalf("revoked fingerprints = %v, want [%s]",
			verified.RevokedCaFingerprints, ca1.fingerprint)
	}

	if _, err := publisher.Publish([]CA{bundleCA(ca1), bundleCA(ca2)}, nil); err == nil {
		t.Fatal("Publish accepted a revoked CA again")
	}
	next, err := publisher.Publish([]CA{bundleCA(ca2)}, nil)
	if err != nil {
		t.Fatalf("publish after resurrection attempt: %v", err)
	}
	envelope, err = os.ReadFile(bundleFile)
	if err != nil {
		t.Fatalf("read next bundle: %v", err)
	}
	verified, err = Verify(envelope, []string{next.SignerKeyID}, now)
	if err != nil {
		t.Fatalf("Verify next bundle: %v", err)
	}
	if len(verified.RevokedCaFingerprints) != 1 ||
		verified.RevokedCaFingerprints[0] != ca1.fingerprint {
		t.Fatalf("next bundle did not keep the permanent deny list: %v",
			verified.RevokedCaFingerprints)
	}

	empty, err := publisher.Publish(nil, nil)
	if err != nil {
		t.Fatalf("publish zero active CAs: %v", err)
	}
	envelope, err = os.ReadFile(bundleFile)
	if err != nil {
		t.Fatalf("read empty-CA bundle: %v", err)
	}
	if _, err := Verify(envelope, []string{empty.SignerKeyID}, now); err != nil {
		t.Fatalf("Verify zero-CA bundle: %v", err)
	}
}

func TestPublisherSigningKeyRotationKeepsGenerationAndOverlappingPins(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	ca := newTestCA(t, "ca-1", now)
	dir := t.TempDir()
	bundleFile := filepath.Join(dir, "trust-bundle.json")
	oldKeyFile := filepath.Join(dir, "signer-key-old.pem")
	newKeyFile := filepath.Join(dir, "signer-key-new.pem")

	oldPublisher := Publisher{
		SigningKeyFile: oldKeyFile,
		BundleFile:     bundleFile,
		Now:            func() time.Time { return now },
	}
	if _, err := oldPublisher.Publish([]CA{bundleCA(ca)}, nil); err != nil {
		t.Fatalf("publish with old key: %v", err)
	}
	oldKey, err := LoadOrCreateSigningKey(oldKeyFile)
	if err != nil {
		t.Fatalf("load old signing key: %v", err)
	}

	newPublisher := Publisher{
		SigningKeyFile: newKeyFile,
		BundleFile:     bundleFile,
		Now:            func() time.Time { return now },
	}
	rotated, err := newPublisher.Publish([]CA{bundleCA(ca)}, nil)
	if err != nil {
		t.Fatalf("publish with rotated key: %v", err)
	}
	if rotated.Generation != 2 {
		t.Fatalf("rotated publication generation = %d, want 2", rotated.Generation)
	}
	newKey, err := LoadOrCreateSigningKey(newKeyFile)
	if err != nil {
		t.Fatalf("load new signing key: %v", err)
	}
	if newKey.Pin() == oldKey.Pin() {
		t.Fatal("new signing key reused the old pin")
	}
	envelope, err := os.ReadFile(bundleFile)
	if err != nil {
		t.Fatalf("read rotated bundle: %v", err)
	}
	if _, err := Verify(envelope, []string{oldKey.Pin()}, now); err == nil {
		t.Fatal("old pin accepted a bundle signed by the new key")
	}
	if _, err := Verify(envelope, []string{newKey.Pin()}, now); err != nil {
		t.Fatalf("new pin rejected the rotated bundle: %v", err)
	}
	if _, err := Verify(envelope, []string{oldKey.Pin(), newKey.Pin()}, now); err != nil {
		t.Fatalf("overlapping old and new pins rejected the rotated bundle: %v", err)
	}
}

func TestSigningKeyRejectsLoosePermissionsAndRedactsOutput(t *testing.T) {
	keyFile := filepath.Join(t.TempDir(), "signer-key.pem")
	key, err := LoadOrCreateSigningKey(keyFile)
	if err != nil {
		t.Fatalf("LoadOrCreateSigningKey: %v", err)
	}
	if err := ValidatePin(key.Pin()); err != nil {
		t.Fatalf("signing key pin: %v", err)
	}
	keyData, err := os.ReadFile(keyFile)
	if err != nil {
		t.Fatalf("read signing key: %v", err)
	}
	secretLine := strings.Split(strings.TrimSpace(string(keyData)), "\n")[1]
	for _, rendered := range []string{
		fmt.Sprintf("%v", key),
		fmt.Sprintf("%#v", key),
		fmt.Sprintf("%v", *key),
		fmt.Sprintf("%#v", *key),
	} {
		if strings.Contains(rendered, "PRIVATE KEY") || strings.Contains(rendered, secretLine) {
			t.Fatalf("signing key formatting leaked private key material: %s", rendered)
		}
	}

	if err := os.Chmod(keyFile, 0o644); err != nil {
		t.Fatalf("chmod signing key: %v", err)
	}
	if _, err := LoadOrCreateSigningKey(keyFile); err == nil {
		t.Fatal("LoadOrCreateSigningKey accepted a key readable by other users")
	}
}

func TestPublisherFailsClosedOnMalformedPreviousBundleAndInvalidInput(t *testing.T) {
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	ca := newTestCA(t, "ca-1", now)
	dir := t.TempDir()
	bundleFile := filepath.Join(dir, "trust-bundle.json")
	if err := os.WriteFile(bundleFile, []byte("{not json"), 0o644); err != nil {
		t.Fatalf("write malformed previous bundle: %v", err)
	}
	publisher := Publisher{
		SigningKeyFile: filepath.Join(dir, "signer-key.pem"),
		BundleFile:     bundleFile,
		Now:            func() time.Time { return now },
	}
	if _, err := publisher.Publish([]CA{bundleCA(ca)}, nil); err == nil {
		t.Fatal("Publish overwrote a malformed previous bundle")
	}

	fresh := Publisher{
		SigningKeyFile: filepath.Join(t.TempDir(), "signer-key.pem"),
		BundleFile:     filepath.Join(t.TempDir(), "trust-bundle.json"),
		Lifetime:       25 * time.Hour,
		Now:            func() time.Time { return now },
	}
	if _, err := fresh.Publish([]CA{bundleCA(ca)}, nil); err == nil {
		t.Fatal("Publish accepted a lifetime over 24 hours")
	}

	expiredCA := newTestCA(t, "ca-expired", now.Add(-11*365*24*time.Hour))
	valid := Publisher{
		SigningKeyFile: filepath.Join(t.TempDir(), "signer-key.pem"),
		BundleFile:     filepath.Join(t.TempDir(), "trust-bundle.json"),
		Now:            func() time.Time { return now },
	}
	if _, err := valid.Publish([]CA{bundleCA(expiredCA)}, nil); err == nil {
		t.Fatal("Publish accepted an expired CA")
	}
	if _, err := valid.Publish(make([]CA, 9), nil); err == nil {
		t.Fatal("Publish accepted more than eight active CAs")
	}
}
