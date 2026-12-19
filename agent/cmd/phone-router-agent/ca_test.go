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
