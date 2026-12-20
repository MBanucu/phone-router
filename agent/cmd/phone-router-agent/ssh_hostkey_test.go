package main

import (
	"bytes"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func cliSSHString(value []byte) []byte {
	out := make([]byte, 4+len(value))
	binary.BigEndian.PutUint32(out[:4], uint32(len(value)))
	copy(out[4:], value)
	return out
}

func cliPublicKeyFile(t *testing.T, dir, name string, seed byte) (string, string) {
	t.Helper()
	private := ed25519.NewKeyFromSeed(bytes.Repeat([]byte{seed}, ed25519.SeedSize))
	public := private.Public().(ed25519.PublicKey)
	blob := append(cliSSHString([]byte("ssh-ed25519")), cliSSHString(public)...)
	encoded := base64.StdEncoding.EncodeToString(blob)
	digest := sha256.Sum256(blob)
	fingerprint := "SHA256:" + base64.RawStdEncoding.EncodeToString(digest[:])
	path := filepath.Join(dir, name)
	if err := os.WriteFile(path, []byte("ssh-ed25519 "+encoded+" cli@test\n"), 0o600); err != nil {
		t.Fatalf("write public key %s: %v", name, err)
	}
	return path, fingerprint
}

func TestRunSSHHostkeyPinVerifyStageRetireLifecycle(t *testing.T) {
	dir := t.TempDir()
	oldPub, oldFingerprint := cliPublicKeyFile(t, dir, "old.pub", 0x44)
	newPub, newFingerprint := cliPublicKeyFile(t, dir, "new.pub", 0x55)
	knownHosts := filepath.Join(dir, "known_hosts")

	var stdout, stderr bytes.Buffer
	code := run([]string{
		"ssh-hostkey", "pin",
		"--known-hosts", knownHosts,
		"--public-key", oldPub,
		"--fingerprint", oldFingerprint,
	}, tokenEnv, &stdout, &stderr)
	if code != 0 {
		t.Fatalf("pin exit = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stdout.String() != "pinned alias=phone-router-ssh fingerprint="+oldFingerprint+"\n" {
		t.Fatalf("pin stdout = %q", stdout.String())
	}
	if stderr.Len() != 0 {
		t.Fatalf("pin stderr = %q, want empty", stderr.String())
	}
	info, err := os.Stat(knownHosts)
	if err != nil {
		t.Fatalf("stat pin file: %v", err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("pin file mode = %o, want 600", info.Mode().Perm())
	}

	stdout.Reset()
	stderr.Reset()
	code = run([]string{
		"ssh-hostkey", "verify",
		"--known-hosts", knownHosts,
		"--server-key", oldPub,
	}, tokenEnv, &stdout, &stderr)
	if code != 0 {
		t.Fatalf("verify exit = %d, want 0; stderr: %s", code, stderr.String())
	}
	for _, want := range []string{
		"verified alias=phone-router-ssh",
		"pins=1",
		"fingerprints=" + oldFingerprint,
		"matched=" + oldFingerprint,
	} {
		if !strings.Contains(stdout.String(), want) {
			t.Fatalf("verify stdout = %q, want %q", stdout.String(), want)
		}
	}

	stdout.Reset()
	stderr.Reset()
	code = run([]string{
		"ssh-hostkey", "stage-rotation",
		"--known-hosts", knownHosts,
		"--public-key", newPub,
		"--fingerprint", newFingerprint,
	}, tokenEnv, &stdout, &stderr)
	if code != 0 {
		t.Fatalf("stage-rotation exit = %d, want 0; stderr: %s", code, stderr.String())
	}
	wantStage := "staged alias=phone-router-ssh added=" + newFingerprint +
		" active=" + oldFingerprint + "," + newFingerprint + "\n"
	if stdout.String() != wantStage {
		t.Fatalf("stage-rotation stdout = %q, want %q", stdout.String(), wantStage)
	}

	for _, serverKey := range []string{oldPub, newPub} {
		stdout.Reset()
		stderr.Reset()
		code = run([]string{
			"ssh-hostkey", "verify",
			"--known-hosts", knownHosts,
			"--server-key", serverKey,
		}, tokenEnv, &stdout, &stderr)
		if code != 0 {
			t.Fatalf("verify overlap exit = %d, want 0; stderr: %s", code, stderr.String())
		}
	}

	stdout.Reset()
	stderr.Reset()
	code = run([]string{
		"ssh-hostkey", "retire-old",
		"--known-hosts", knownHosts,
		"--fingerprint", oldFingerprint,
	}, tokenEnv, &stdout, &stderr)
	if code != 0 {
		t.Fatalf("retire-old exit = %d, want 0; stderr: %s", code, stderr.String())
	}
	wantRetire := "retired alias=phone-router-ssh removed=" + oldFingerprint +
		" remaining=" + newFingerprint + "\n"
	if stdout.String() != wantRetire {
		t.Fatalf("retire-old stdout = %q, want %q", stdout.String(), wantRetire)
	}

	stdout.Reset()
	stderr.Reset()
	code = run([]string{
		"ssh-hostkey", "verify",
		"--known-hosts", knownHosts,
		"--server-key", oldPub,
	}, tokenEnv, &stdout, &stderr)
	if code != 1 {
		t.Fatalf("verify retired key exit = %d, want 1", code)
	}
	if !strings.Contains(stderr.String(), "not pinned") {
		t.Fatalf("verify retired key stderr = %q, want not pinned", stderr.String())
	}
	if stdout.Len() != 0 {
		t.Fatalf("verify retired key stdout = %q, want empty", stdout.String())
	}

	stdout.Reset()
	stderr.Reset()
	code = run([]string{
		"ssh-hostkey", "verify",
		"--known-hosts", knownHosts,
		"--server-key", newPub,
	}, tokenEnv, &stdout, &stderr)
	if code != 0 {
		t.Fatalf("verify new key exit = %d, want 0; stderr: %s", code, stderr.String())
	}
}

func TestRunSSHHostkeyFailsClosedOnWrongPinAndUnknownKey(t *testing.T) {
	dir := t.TempDir()
	oldPub, oldFingerprint := cliPublicKeyFile(t, dir, "old.pub", 0x66)
	otherPub, otherFingerprint := cliPublicKeyFile(t, dir, "other.pub", 0x77)
	knownHosts := filepath.Join(dir, "known_hosts")

	var stdout, stderr bytes.Buffer
	code := run([]string{
		"ssh-hostkey", "pin",
		"--known-hosts", knownHosts,
		"--public-key", oldPub,
		"--fingerprint", otherFingerprint,
	}, tokenEnv, &stdout, &stderr)
	if code != 1 {
		t.Fatalf("mismatched pin exit = %d, want 1", code)
	}
	if !strings.Contains(stderr.String(), "fingerprint mismatch") {
		t.Fatalf("mismatched pin stderr = %q, want fingerprint mismatch", stderr.String())
	}
	if _, err := os.Stat(knownHosts); !os.IsNotExist(err) {
		t.Fatalf("mismatched pin left a file behind: %v", err)
	}

	stdout.Reset()
	stderr.Reset()
	code = run([]string{
		"ssh-hostkey", "pin",
		"--known-hosts", knownHosts,
		"--public-key", oldPub,
		"--fingerprint", oldFingerprint,
	}, tokenEnv, &stdout, &stderr)
	if code != 0 {
		t.Fatalf("pin exit = %d, want 0; stderr: %s", code, stderr.String())
	}

	stdout.Reset()
	stderr.Reset()
	code = run([]string{
		"ssh-hostkey", "verify",
		"--known-hosts", knownHosts,
		"--server-key", otherPub,
	}, tokenEnv, &stdout, &stderr)
	if code != 1 {
		t.Fatalf("unknown key exit = %d, want 1", code)
	}
	if !strings.Contains(stderr.String(), "not pinned") {
		t.Fatalf("unknown key stderr = %q, want not pinned", stderr.String())
	}
	if stdout.Len() != 0 {
		t.Fatalf("unknown key stdout = %q, want empty", stdout.String())
	}

	if err := os.Chmod(knownHosts, 0o644); err != nil {
		t.Fatal(err)
	}
	stdout.Reset()
	stderr.Reset()
	code = run([]string{
		"ssh-hostkey", "verify",
		"--known-hosts", knownHosts,
	}, tokenEnv, &stdout, &stderr)
	if code != 1 {
		t.Fatalf("loose-mode verify exit = %d, want 1", code)
	}
	if !strings.Contains(stderr.String(), "0600") {
		t.Fatalf("loose-mode verify stderr = %q, want 0600", stderr.String())
	}
}

func TestRunSSHHostkeyRejectsUsageAndPrivateKeyMaterial(t *testing.T) {
	dir := t.TempDir()
	privatePath := filepath.Join(dir, "private.key")
	if err := os.WriteFile(
		privatePath,
		[]byte("-----BEGIN OPENSSH PRIVATE KEY-----\nSECRET-PRIVATE-BODY\n"),
		0o600,
	); err != nil {
		t.Fatal(err)
	}
	knownHosts := filepath.Join(dir, "known_hosts")
	_, fingerprint := cliPublicKeyFile(t, dir, "unused.pub", 0x88)

	for _, args := range [][]string{
		{"ssh-hostkey"},
		{"ssh-hostkey", "unknown"},
		{"ssh-hostkey", "pin", "--known-hosts", knownHosts, "--public-key", privatePath},
		{"ssh-hostkey", "retire-old", "--known-hosts", knownHosts},
	} {
		var stdout, stderr bytes.Buffer
		code := run(args, tokenEnv, &stdout, &stderr)
		if code != 2 {
			t.Fatalf("args %v exit = %d, want 2", args, code)
		}
		if stdout.Len() != 0 {
			t.Fatalf("args %v stdout = %q, want empty", args, stdout.String())
		}
		if !strings.Contains(stderr.String(), "usage: phone-router-agent ssh-hostkey") {
			t.Fatalf("args %v stderr = %q, want ssh-hostkey usage", args, stderr.String())
		}
	}

	var stdout, stderr bytes.Buffer
	code := run([]string{
		"ssh-hostkey", "pin",
		"--known-hosts", knownHosts,
		"--public-key", privatePath,
		"--fingerprint", fingerprint,
	}, tokenEnv, &stdout, &stderr)
	if code != 1 {
		t.Fatalf("private key pin exit = %d, want 1", code)
	}
	if !strings.Contains(strings.ToLower(stderr.String()), "private") {
		t.Fatalf("private key stderr = %q, want private key error", stderr.String())
	}
	if strings.Contains(stderr.String(), "SECRET-PRIVATE-BODY") {
		t.Fatalf("private key stderr leaked private key material: %q", stderr.String())
	}
	if _, err := os.Stat(knownHosts); !os.IsNotExist(err) {
		t.Fatalf("private key pin left a pin file behind: %v", err)
	}
}
