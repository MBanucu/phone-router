package localca

import (
	"bytes"
	"crypto/x509"
	"encoding/pem"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func readCAKey(t *testing.T, dir string) []byte {
	t.Helper()
	data, err := os.ReadFile(filepath.Join(dir, caKeyFileName))
	if err != nil {
		t.Fatalf("read CA key: %v", err)
	}
	return data
}

func parseCertificatePEM(t *testing.T, data []byte) *x509.Certificate {
	t.Helper()
	block, _ := pem.Decode(data)
	if block == nil || block.Type != "CERTIFICATE" {
		t.Fatalf("data does not contain one certificate PEM block: %q", data)
	}
	certificate, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		t.Fatalf("parse certificate: %v", err)
	}
	return certificate
}

func TestLoadOrCreateCreatesCAWithPublicBundleAnd0600Key(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "ca")

	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}

	keyPath := filepath.Join(dir, caKeyFileName)
	info, err := os.Stat(keyPath)
	if err != nil {
		t.Fatalf("stat CA key: %v", err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("CA key mode = %04o, want 0600", info.Mode().Perm())
	}

	bundle := authority.TrustBundlePEM()
	if bytes.Contains(bundle, []byte("PRIVATE KEY")) {
		t.Fatalf("trust bundle contains private key material:\n%s", bundle)
	}
	caCert := parseCertificatePEM(t, bundle)
	if !caCert.IsCA || !caCert.BasicConstraintsValid {
		t.Fatalf("CA certificate is not a valid CA: IsCA=%v BasicConstraintsValid=%v",
			caCert.IsCA, caCert.BasicConstraintsValid)
	}
	if caCert.KeyUsage&x509.KeyUsageCertSign == 0 {
		t.Fatalf("CA certificate KeyUsage = %v, want CertSign", caCert.KeyUsage)
	}

	storedCert, err := os.ReadFile(filepath.Join(dir, caCertFileName))
	if err != nil {
		t.Fatalf("read stored CA certificate: %v", err)
	}
	if !bytes.Equal(storedCert, bundle) {
		t.Fatalf("stored CA certificate does not match trusted bundle")
	}

	keyBlock, _ := pem.Decode(readCAKey(t, dir))
	if keyBlock == nil {
		t.Fatal("CA key file does not contain a PEM block")
	}
	caKey, err := x509.ParseECPrivateKey(keyBlock.Bytes)
	if err != nil {
		t.Fatalf("parse CA private key: %v", err)
	}
	if !caKey.PublicKey.Equal(caCert.PublicKey) {
		t.Fatalf("CA private key does not match CA certificate")
	}
}

func TestLoadOrCreateReusesExistingCA(t *testing.T) {
	dir := t.TempDir()

	first, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("first LoadOrCreate: %v", err)
	}
	firstKey := readCAKey(t, dir)
	second, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("second LoadOrCreate: %v", err)
	}
	if !bytes.Equal(first.TrustBundlePEM(), second.TrustBundlePEM()) {
		t.Fatal("second LoadOrCreate created a different CA certificate")
	}
	if !bytes.Equal(firstKey, readCAKey(t, dir)) {
		t.Fatal("second LoadOrCreate replaced the CA private key")
	}
}

func TestLoadOrCreateRejectsLooseCAKeyPermissions(t *testing.T) {
	dir := t.TempDir()
	if _, err := LoadOrCreate(dir); err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}
	if err := os.Chmod(filepath.Join(dir, caKeyFileName), 0o644); err != nil {
		t.Fatalf("chmod CA key: %v", err)
	}

	if _, err := LoadOrCreate(dir); err == nil {
		t.Fatal("LoadOrCreate accepted a CA key readable by other users")
	}
}

func TestLoadOrCreateRejectsIncompleteCAState(t *testing.T) {
	dir := t.TempDir()
	if _, err := LoadOrCreate(dir); err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}
	if err := os.Remove(filepath.Join(dir, caCertFileName)); err != nil {
		t.Fatalf("remove CA certificate: %v", err)
	}

	if _, err := LoadOrCreate(dir); err == nil {
		t.Fatal("LoadOrCreate accepted a CA key without a CA certificate")
	}
}

func TestIssueSignsDirectoryNameCertificateWith0600PrivateKey(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}

	issued, err := authority.Issue("demo.dir")
	if err != nil {
		t.Fatalf("Issue: %v", err)
	}
	if issued.Name != "demo.dir" {
		t.Fatalf("issued name = %q, want demo.dir", issued.Name)
	}
	if issued.CertPath != filepath.Join(dir, "demo.dir.cert.pem") {
		t.Errorf("cert path = %q, want stored certificate path", issued.CertPath)
	}
	if issued.KeyPath != filepath.Join(dir, "demo.dir.key.pem") {
		t.Errorf("key path = %q, want stored key path", issued.KeyPath)
	}

	keyInfo, err := os.Stat(issued.KeyPath)
	if err != nil {
		t.Fatalf("stat leaf key: %v", err)
	}
	if keyInfo.Mode().Perm() != 0o600 {
		t.Fatalf("leaf key mode = %04o, want 0600", keyInfo.Mode().Perm())
	}

	certPEM, err := os.ReadFile(issued.CertPath)
	if err != nil {
		t.Fatalf("read leaf certificate: %v", err)
	}
	if bytes.Contains(certPEM, []byte("PRIVATE KEY")) {
		t.Fatalf("leaf certificate file contains private key material:\n%s", certPEM)
	}
	leafCert := parseCertificatePEM(t, certPEM)
	if leafCert.IsCA {
		t.Fatal("leaf certificate is marked as a CA")
	}
	if len(leafCert.DNSNames) != 1 || leafCert.DNSNames[0] != "demo.dir" {
		t.Fatalf("leaf DNSNames = %v, want [demo.dir]", leafCert.DNSNames)
	}
	if leafCert.Subject.CommonName != "demo.dir" {
		t.Fatalf("leaf CommonName = %q, want demo.dir", leafCert.Subject.CommonName)
	}
	if !containsExtKeyUsage(leafCert.ExtKeyUsage, x509.ExtKeyUsageServerAuth) {
		t.Fatalf("leaf ExtKeyUsage = %v, want ServerAuth", leafCert.ExtKeyUsage)
	}
	if leafCert.NotAfter.Sub(leafCert.NotBefore) < 24*time.Hour {
		t.Fatalf("leaf validity = %s, want more than one day", leafCert.NotAfter.Sub(leafCert.NotBefore))
	}

	keyData, err := os.ReadFile(issued.KeyPath)
	if err != nil {
		t.Fatalf("read leaf key: %v", err)
	}
	keyBlock, _ := pem.Decode(keyData)
	if keyBlock == nil || keyBlock.Type != "EC PRIVATE KEY" {
		t.Fatalf("leaf key file does not contain an EC private key")
	}
	leafKey, err := x509.ParseECPrivateKey(keyBlock.Bytes)
	if err != nil {
		t.Fatalf("parse leaf private key: %v", err)
	}
	if !leafKey.PublicKey.Equal(leafCert.PublicKey) {
		t.Fatal("leaf private key does not match leaf certificate")
	}

	roots := x509.NewCertPool()
	if !roots.AppendCertsFromPEM(authority.TrustBundlePEM()) {
		t.Fatal("trust bundle is not a valid CA certificate pool")
	}
	if _, err := leafCert.Verify(x509.VerifyOptions{DNSName: "demo.dir", Roots: roots}); err != nil {
		t.Fatalf("leaf certificate does not verify for demo.dir: %v", err)
	}
	if _, err := leafCert.Verify(x509.VerifyOptions{DNSName: "other.dir", Roots: roots}); err == nil {
		t.Fatal("leaf certificate verified for an unissued directory name")
	}
}

func TestIssueNormalizesDirectoryNameCase(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}

	issued, err := authority.Issue("DEMO.DIR")
	if err != nil {
		t.Fatalf("Issue: %v", err)
	}
	if issued.Name != "demo.dir" {
		t.Fatalf("issued name = %q, want normalized demo.dir", issued.Name)
	}
}

func TestIssueReplacesExistingCertificateWithNew0600Key(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}

	first, err := authority.Issue("demo.dir")
	if err != nil {
		t.Fatalf("first Issue: %v", err)
	}
	firstCert := parseCertificatePEM(t, mustRead(t, first.CertPath))
	second, err := authority.Issue("demo.dir")
	if err != nil {
		t.Fatalf("second Issue: %v", err)
	}
	secondCert := parseCertificatePEM(t, mustRead(t, second.CertPath))
	if firstCert.SerialNumber.Cmp(secondCert.SerialNumber) == 0 {
		t.Fatal("reissued certificate kept the old serial number")
	}
	keyInfo, err := os.Stat(second.KeyPath)
	if err != nil {
		t.Fatalf("stat leaf key: %v", err)
	}
	if keyInfo.Mode().Perm() != 0o600 {
		t.Fatalf("leaf key mode after reissue = %04o, want 0600", keyInfo.Mode().Perm())
	}
}

func TestIssueRejectsInvalidDirectoryNames(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}

	for _, name := range []string{
		"",
		"demo",
		"demo.example",
		"demo.dir.evil",
		"../demo.dir",
		"demo..dir",
		"-bad.dir",
		"bad-.dir",
		"bad label.dir",
		".dir",
		"*.dir",
		"demo.dir/path",
		"demo_dir",
	} {
		if _, err := authority.Issue(name); err == nil {
			t.Errorf("Issue(%q) succeeded, want error", name)
		}
	}
}

func TestAuthorityFormattingDoesNotPrintPrivateKey(t *testing.T) {
	dir := t.TempDir()
	authority, err := LoadOrCreate(dir)
	if err != nil {
		t.Fatalf("LoadOrCreate: %v", err)
	}
	keyData := readCAKey(t, dir)
	keyLines := bytes.Split(bytes.TrimSpace(keyData), []byte("\n"))
	if len(keyLines) < 2 {
		t.Fatal("CA key PEM is unexpectedly short")
	}
	secretLine := string(keyLines[1])
	for _, rendered := range []string{
		fmt.Sprintf("%v", authority),
		fmt.Sprintf("%#v", authority),
		fmt.Sprintf("%v", *authority),
		fmt.Sprintf("%#v", *authority),
	} {
		if strings.Contains(rendered, "PRIVATE KEY") || strings.Contains(rendered, secretLine) {
			t.Fatalf("formatting leaked the CA private key: %s", rendered)
		}
	}
}

func containsExtKeyUsage(usages []x509.ExtKeyUsage, wanted x509.ExtKeyUsage) bool {
	for _, usage := range usages {
		if usage == wanted {
			return true
		}
	}
	return false
}

func mustRead(t *testing.T, path string) []byte {
	t.Helper()
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read %s: %v", path, err)
	}
	return data
}
