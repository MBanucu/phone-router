package main

import (
	"bytes"
	"crypto/x509"
	"encoding/pem"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestRunCABundlePrintsOnlyPublicCertificate(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "ca")
	var stdout, stderr bytes.Buffer

	code := run([]string{"ca", "bundle", "--dir", dir}, tokenEnv, &stdout, &stderr)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stderr.Len() != 0 {
		t.Errorf("stderr = %q, want empty", stderr.String())
	}
	output := stdout.String()
	if strings.Contains(output, "PRIVATE KEY") {
		t.Fatalf("bundle output leaked private key material:\n%s", output)
	}
	block, _ := pem.Decode([]byte(output))
	if block == nil || block.Type != "CERTIFICATE" {
		t.Fatalf("bundle output is not a certificate PEM:\n%s", output)
	}
	certificate, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		t.Fatalf("parse bundle certificate: %v", err)
	}
	if !certificate.IsCA {
		t.Fatal("bundle certificate is not a CA")
	}

	keyInfo, err := os.Stat(filepath.Join(dir, "ca-key.pem"))
	if err != nil {
		t.Fatalf("stat CA key: %v", err)
	}
	if keyInfo.Mode().Perm() != 0o600 {
		t.Fatalf("CA key mode = %04o, want 0600", keyInfo.Mode().Perm())
	}
}

func TestRunCAIssueWritesFilesAndNeverPrintsPrivateKey(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "ca")
	var stdout, stderr bytes.Buffer

	code := run(
		[]string{"ca", "issue", "--dir", dir, "--name", "demo.dir"},
		tokenEnv,
		&stdout,
		&stderr,
	)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stderr.Len() != 0 {
		t.Errorf("stderr = %q, want empty", stderr.String())
	}
	output := stdout.String()
	if strings.Contains(output, "PRIVATE KEY") {
		t.Fatalf("issue output leaked private key material:\n%s", output)
	}
	if !strings.Contains(output, "issued name=demo.dir") {
		t.Errorf("issue output = %q, want issued name", output)
	}

	certPath := filepath.Join(dir, "demo.dir.cert.pem")
	keyPath := filepath.Join(dir, "demo.dir.key.pem")
	keyData, err := os.ReadFile(keyPath)
	if err != nil {
		t.Fatalf("read leaf key: %v", err)
	}
	keyLines := bytes.Split(bytes.TrimSpace(keyData), []byte("\n"))
	if len(keyLines) < 2 {
		t.Fatal("leaf key PEM is unexpectedly short")
	}
	if strings.Contains(output, string(keyLines[1])) {
		t.Fatalf("issue output leaked leaf key material:\n%s", output)
	}
	keyInfo, err := os.Stat(keyPath)
	if err != nil {
		t.Fatalf("stat leaf key: %v", err)
	}
	if keyInfo.Mode().Perm() != 0o600 {
		t.Fatalf("leaf key mode = %04o, want 0600", keyInfo.Mode().Perm())
	}
	certData, err := os.ReadFile(certPath)
	if err != nil {
		t.Fatalf("read leaf certificate: %v", err)
	}
	if bytes.Contains(certData, []byte("PRIVATE KEY")) {
		t.Fatal("leaf certificate file contains private key material")
	}
	block, _ := pem.Decode(certData)
	if block == nil {
		t.Fatal("leaf certificate file has no PEM block")
	}
	leaf, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		t.Fatalf("parse leaf certificate: %v", err)
	}
	if len(leaf.DNSNames) != 1 || leaf.DNSNames[0] != "demo.dir" {
		t.Fatalf("leaf DNSNames = %v, want [demo.dir]", leaf.DNSNames)
	}
}

func TestRunCAIssueRejectsNonDirectoryName(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "ca")
	var stdout, stderr bytes.Buffer

	code := run(
		[]string{"ca", "issue", "--dir", dir, "--name", "demo.example"},
		tokenEnv,
		&stdout,
		&stderr,
	)

	if code != 2 {
		t.Fatalf("run exit code = %d, want 2; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if strings.Contains(stderr.String(), "PRIVATE KEY") {
		t.Fatalf("error output leaked private key material:\n%s", stderr.String())
	}
	if _, err := os.Stat(dir); !os.IsNotExist(err) {
		t.Errorf("invalid name created CA directory %s", dir)
	}
}

func TestRunCARotateAndRevokeOverlapThenDestroyOldKey(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "ca")
	var stdout, stderr bytes.Buffer
	if code := run([]string{"ca", "bundle", "--dir", dir}, tokenEnv, &stdout, &stderr); code != 0 {
		t.Fatalf("ca bundle exit code = %d; stderr: %s", code, stderr.String())
	}
	firstBlock, _ := pem.Decode(stdout.Bytes())
	if firstBlock == nil {
		t.Fatalf("initial bundle is not a PEM certificate:\n%s", stdout.String())
	}
	firstCert, err := x509.ParseCertificate(firstBlock.Bytes)
	if err != nil {
		t.Fatalf("parse initial CA: %v", err)
	}

	stdout.Reset()
	stderr.Reset()
	code := run([]string{"ca", "rotate", "--dir", dir}, tokenEnv, &stdout, &stderr)
	if code != 0 {
		t.Fatalf("ca rotate exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	output := stdout.String()
	if strings.Contains(output, "PRIVATE KEY") {
		t.Fatalf("rotate output leaked private key material:\n%s", output)
	}
	if !strings.Contains(output, "rotated id=dir-local-ca-2") ||
		!strings.Contains(output, "fingerprint=sha256:") {
		t.Fatalf("rotate output = %q, want rotated id and fingerprint", output)
	}

	stdout.Reset()
	stderr.Reset()
	if code := run([]string{"ca", "bundle", "--dir", dir}, tokenEnv, &stdout, &stderr); code != 0 {
		t.Fatalf("ca bundle after rotate exit code = %d; stderr: %s", code, stderr.String())
	}
	if certificates := countPEMCertificates(t, stdout.Bytes()); certificates != 2 {
		t.Fatalf("bundle after rotate has %d certificates, want 2", certificates)
	}

	stdout.Reset()
	stderr.Reset()
	code = run(
		[]string{"ca", "revoke", "--dir", dir, "--id", "dir-local-ca-1"},
		tokenEnv,
		&stdout,
		&stderr,
	)
	if code != 0 {
		t.Fatalf("ca revoke exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	output = stdout.String()
	if strings.Contains(output, "PRIVATE KEY") {
		t.Fatalf("revoke output leaked private key material:\n%s", output)
	}
	if !strings.Contains(output, "revoked id=dir-local-ca-1") ||
		!strings.Contains(output, "fingerprint=sha256:") {
		t.Fatalf("revoke output = %q, want revoked id and fingerprint", output)
	}
	if _, err := os.Stat(filepath.Join(dir, "ca-key.pem")); !os.IsNotExist(err) {
		t.Fatalf("revoked CA private key still exists: %v", err)
	}
	rotatedKeyInfo, err := os.Stat(filepath.Join(dir, "ca-dir-local-ca-2-key.pem"))
	if err != nil {
		t.Fatalf("stat rotated CA key: %v", err)
	}
	if rotatedKeyInfo.Mode().Perm() != 0o600 {
		t.Fatalf("rotated CA key mode = %04o, want 0600", rotatedKeyInfo.Mode().Perm())
	}

	stdout.Reset()
	stderr.Reset()
	if code := run([]string{"ca", "bundle", "--dir", dir}, tokenEnv, &stdout, &stderr); code != 0 {
		t.Fatalf("ca bundle after revoke exit code = %d; stderr: %s", code, stderr.String())
	}
	block, rest := pem.Decode(stdout.Bytes())
	if block == nil || len(bytes.TrimSpace(rest)) != 0 {
		t.Fatalf("bundle after revoke must contain exactly one certificate:\n%s", stdout.String())
	}
	remaining, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		t.Fatalf("parse remaining CA: %v", err)
	}
	if bytes.Equal(remaining.Raw, firstCert.Raw) {
		t.Fatal("bundle after revoke still contains the revoked CA")
	}
}

func TestRunCARotateAndRevokeRequireFlags(t *testing.T) {
	for _, args := range [][]string{
		{"ca", "rotate"},
		{"ca", "revoke", "--dir", t.TempDir()},
	} {
		var stdout, stderr bytes.Buffer
		if code := run(args, tokenEnv, &stdout, &stderr); code != 2 {
			t.Fatalf("run(%v) exit code = %d, want 2; stderr: %s", args, code, stderr.String())
		}
		if stdout.Len() != 0 {
			t.Fatalf("run(%v) stdout = %q, want empty", args, stdout.String())
		}
	}
}

func countPEMCertificates(t *testing.T, data []byte) int {
	t.Helper()
	count := 0
	rest := data
	for {
		block, remainder := pem.Decode(rest)
		if block == nil {
			break
		}
		if block.Type != "CERTIFICATE" {
			t.Fatalf("unexpected PEM block type %q", block.Type)
		}
		count++
		rest = remainder
	}
	if len(bytes.TrimSpace(rest)) != 0 {
		t.Fatalf("trailing PEM data: %q", rest)
	}
	return count
}

func TestRunCARequiresDirectoryFlag(t *testing.T) {
	var stdout, stderr bytes.Buffer

	code := run([]string{"ca", "bundle"}, tokenEnv, &stdout, &stderr)

	if code != 2 {
		t.Fatalf("run exit code = %d, want 2; stderr: %s", code, stderr.String())
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
}
