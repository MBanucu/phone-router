package sshhostkey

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

const (
	oldSeed = byte(0x11)
	newSeed = byte(0x22)
	badSeed = byte(0x33)
)

func sshString(value []byte) []byte {
	out := make([]byte, 4+len(value))
	binary.BigEndian.PutUint32(out[:4], uint32(len(value)))
	copy(out[4:], value)
	return out
}

func publicKeyMaterial(t *testing.T, seed byte) (string, HostKey) {
	t.Helper()
	private := ed25519.NewKeyFromSeed(bytes.Repeat([]byte{seed}, ed25519.SeedSize))
	public := private.Public().(ed25519.PublicKey)
	blob := append(sshString([]byte(KeyType)), sshString(public)...)
	encoded := base64.StdEncoding.EncodeToString(blob)
	digest := sha256.Sum256(blob)
	fingerprint := "SHA256:" + base64.RawStdEncoding.EncodeToString(digest[:])
	line := KeyType + " " + encoded + " test@example"
	key := HostKey{
		Type:        KeyType,
		Blob:        blob,
		Encoded:     encoded,
		Fingerprint: fingerprint,
	}
	return line, key
}

func writePin(t *testing.T, keys ...HostKey) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "known_hosts")
	var content strings.Builder
	for _, key := range keys {
		content.WriteString(FormatLine(key))
		content.WriteString("\n")
	}
	if err := os.WriteFile(path, []byte(content.String()), 0o600); err != nil {
		t.Fatalf("write pin file: %v", err)
	}
	return path
}

func TestParsePublicKeyComputesOpenSSHSHA256Fingerprint(t *testing.T) {
	line, want := publicKeyMaterial(t, oldSeed)

	key, err := ParsePublicKey([]byte(line + "\n"))

	if err != nil {
		t.Fatalf("ParsePublicKey: %v", err)
	}
	if key.Type != KeyType {
		t.Fatalf("key type = %q, want %q", key.Type, KeyType)
	}
	if key.Encoded != want.Encoded {
		t.Fatalf("encoded blob = %q, want %q", key.Encoded, want.Encoded)
	}
	if key.Fingerprint != want.Fingerprint {
		t.Fatalf("fingerprint = %q, want %q", key.Fingerprint, want.Fingerprint)
	}
	if !strings.HasPrefix(key.Fingerprint, "SHA256:") {
		t.Fatalf("fingerprint = %q, want SHA256 prefix", key.Fingerprint)
	}
	if len(strings.TrimPrefix(key.Fingerprint, "SHA256:")) != 43 {
		t.Fatalf("fingerprint = %q, want 43 unpadded base64 characters", key.Fingerprint)
	}
}

func TestParsePublicKeyRejectsInvalidMaterial(t *testing.T) {
	_, key := publicKeyMaterial(t, oldSeed)
	header := make([]byte, 4+len(KeyType)+4+31)
	binary.BigEndian.PutUint32(header[:4], uint32(len(KeyType)))
	copy(header[4:], KeyType)
	offset := 4 + len(KeyType)
	binary.BigEndian.PutUint32(header[offset:offset+4], 31)
	shortKey := base64.StdEncoding.EncodeToString(header)
	trailing := append(append([]byte{}, key.Blob...), 0x7f)
	rsaBlob := append(sshString([]byte("ssh-rsa")), sshString([]byte{0x01, 0x02})...)

	cases := []struct {
		name string
		data []byte
		want string
	}{
		{name: "empty", data: nil, want: "empty"},
		{name: "private key", data: []byte("-----BEGIN OPENSSH PRIVATE KEY-----\nsecret\n"), want: "private"},
		{name: "rsa key", data: []byte("ssh-rsa " + base64.StdEncoding.EncodeToString(rsaBlob)), want: "ssh-ed25519"},
		{name: "certificate key", data: []byte("ssh-ed25519-cert-v01@openssh.com " + key.Encoded), want: "ssh-ed25519"},
		{name: "bad base64", data: []byte("ssh-ed25519 !!!!"), want: "base64"},
		{name: "short key blob", data: []byte("ssh-ed25519 " + shortKey), want: "ed25519"},
		{name: "trailing blob bytes", data: []byte("ssh-ed25519 " + base64.StdEncoding.EncodeToString(trailing)), want: "trailing"},
		{name: "multiple lines", data: []byte(key.Type + " " + key.Encoded + "\n" + key.Type + " " + key.Encoded + "\n"), want: "one public key"},
		{name: "carriage return", data: []byte(key.Type + " " + key.Encoded + "\r\n"), want: "control"},
		{name: "oversized", data: bytes.Repeat([]byte("a"), maxPublicKeyBytes+1), want: "exceeds"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			_, err := ParsePublicKey(tc.data)
			if err == nil {
				t.Fatal("ParsePublicKey accepted invalid input")
			}
			if !strings.Contains(strings.ToLower(err.Error()), tc.want) {
				t.Fatalf("error = %q, want %q", err.Error(), tc.want)
			}
		})
	}
}

func TestCheckFingerprintRequiresExactTrustedForm(t *testing.T) {
	_, key := publicKeyMaterial(t, oldSeed)
	_, other := publicKeyMaterial(t, newSeed)

	if err := CheckFingerprint(key, key.Fingerprint); err != nil {
		t.Fatalf("CheckFingerprint rejected matching pin: %v", err)
	}
	if err := CheckFingerprint(key, other.Fingerprint); err == nil {
		t.Fatal("CheckFingerprint accepted a different key fingerprint")
	} else if !strings.Contains(err.Error(), "fingerprint mismatch") {
		t.Fatalf("mismatch error = %q, want fingerprint mismatch", err.Error())
	}
	for _, malformed := range []string{
		"",
		"sha256:" + strings.Repeat("a", 64),
		"SHA256:" + strings.Repeat("a", 42),
		key.Fingerprint + "=",
		"MD5:aa:bb",
	} {
		if err := CheckFingerprint(key, malformed); err == nil {
			t.Fatalf("CheckFingerprint accepted malformed pin %q", malformed)
		}
	}
}

func TestPinWritesStrictKnownHostsWith0600(t *testing.T) {
	line, key := publicKeyMaterial(t, oldSeed)
	path := filepath.Join(t.TempDir(), "known_hosts")

	pinned, err := Pin(path, []byte(line), key.Fingerprint)

	if err != nil {
		t.Fatalf("Pin: %v", err)
	}
	if !pinned.Equal(key) {
		t.Fatal("Pin returned a different host key")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read pin file: %v", err)
	}
	wantLine := Alias + " " + KeyType + " " + key.Encoded + "\n"
	if string(data) != wantLine {
		t.Fatalf("pin file = %q, want %q", data, wantLine)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatalf("stat pin file: %v", err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("pin file mode = %o, want 600", info.Mode().Perm())
	}
	loaded, err := Load(path)
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if len(loaded) != 1 || !loaded[0].Equal(key) {
		t.Fatalf("loaded keys = %+v, want the pinned key", loaded)
	}
}

func TestPinRefusesOverwriteAndMismatch(t *testing.T) {
	line, key := publicKeyMaterial(t, oldSeed)
	_, other := publicKeyMaterial(t, newSeed)

	path := writePin(t, key)
	if _, err := Pin(path, []byte(line), key.Fingerprint); err == nil {
		t.Fatal("Pin overwrote an existing pin file")
	} else if !strings.Contains(err.Error(), "already exists") {
		t.Fatalf("overwrite error = %q, want already exists", err.Error())
	}

	fresh := filepath.Join(t.TempDir(), "fresh_known_hosts")
	if _, err := Pin(fresh, []byte(line), other.Fingerprint); err == nil {
		t.Fatal("Pin accepted a key that does not match the trusted fingerprint")
	} else if !strings.Contains(err.Error(), "fingerprint mismatch") {
		t.Fatalf("mismatch error = %q, want fingerprint mismatch", err.Error())
	}
	if _, err := os.Stat(fresh); !os.IsNotExist(err) {
		t.Fatalf("failed Pin left a file behind: %v", err)
	}
}

func TestLoadRejectsUnsafeOrMalformedPinFiles(t *testing.T) {
	line, key := publicKeyMaterial(t, oldSeed)
	_, other := publicKeyMaterial(t, newSeed)
	_, third := publicKeyMaterial(t, badSeed)
	valid := FormatLine(key) + "\n"

	cases := []struct {
		name    string
		prepare func(t *testing.T) string
		want    string
	}{
		{
			name: "missing",
			prepare: func(t *testing.T) string {
				return filepath.Join(t.TempDir(), "missing_known_hosts")
			},
			want: "missing",
		},
		{
			name: "empty",
			prepare: func(t *testing.T) string {
				path := filepath.Join(t.TempDir(), "known_hosts")
				if err := os.WriteFile(path, nil, 0o600); err != nil {
					t.Fatal(err)
				}
				return path
			},
			want: "empty",
		},
		{
			name: "loose permissions",
			prepare: func(t *testing.T) string {
				path := writePin(t, key)
				if err := os.Chmod(path, 0o644); err != nil {
					t.Fatal(err)
				}
				return path
			},
			want: "0600",
		},
		{
			name: "symlink",
			prepare: func(t *testing.T) string {
				target := writePin(t, key)
				link := filepath.Join(t.TempDir(), "link_known_hosts")
				if err := os.Symlink(target, link); err != nil {
					t.Fatal(err)
				}
				return link
			},
			want: "regular",
		},
		{
			name: "directory",
			prepare: func(t *testing.T) string {
				return t.TempDir()
			},
			want: "regular",
		},
		{
			name: "wrong alias",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, "other-host "+KeyType+" "+key.Encoded+"\n")
			},
			want: "alias",
		},
		{
			name: "wildcard alias",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, "*.example "+KeyType+" "+key.Encoded+"\n")
			},
			want: "alias",
		},
		{
			name: "hashed alias",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, "|1|abc=|def= "+KeyType+" "+key.Encoded+"\n")
			},
			want: "alias",
		},
		{
			name: "revoked marker",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, "@revoked "+valid)
			},
			want: "alias",
		},
		{
			name: "wrong key type",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, Alias+" ssh-rsa "+key.Encoded+"\n")
			},
			want: "key type",
		},
		{
			name: "duplicate key",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, valid+valid)
			},
			want: "duplicate",
		},
		{
			name: "more than two keys",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, FormatLine(key)+"\n"+FormatLine(other)+"\n"+FormatLine(third)+"\n")
			},
			want: "at most 2",
		},
		{
			name: "private key marker",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, "-----BEGIN OPENSSH PRIVATE KEY-----\n"+valid)
			},
			want: "private",
		},
		{
			name: "comment line",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, "# managed by hand\n"+valid)
			},
			want: "unexpected",
		},
		{
			name: "carriage return",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, strings.TrimSuffix(valid, "\n")+"\r\n")
			},
			want: "control",
		},
		{
			name: "oversized",
			prepare: func(t *testing.T) string {
				return rawPinFile(t, valid+strings.Repeat("#", maxPinFileBytes)+"\n")
			},
			want: "exceeds",
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			path := tc.prepare(t)
			_, err := Load(path)
			if err == nil {
				t.Fatal("Load accepted an unsafe or malformed pin file")
			}
			if !strings.Contains(strings.ToLower(err.Error()), tc.want) {
				t.Fatalf("error = %q, want %q", err.Error(), tc.want)
			}
		})
	}
	_ = line
}

func rawPinFile(t *testing.T, content string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "known_hosts")
	if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
		t.Fatalf("write raw pin file: %v", err)
	}
	return path
}

func TestStageRotationAddsOverlapAndVerifyAcceptsBoth(t *testing.T) {
	oldLine, oldKey := publicKeyMaterial(t, oldSeed)
	newLine, newKey := publicKeyMaterial(t, newSeed)
	badLine, _ := publicKeyMaterial(t, badSeed)
	path := filepath.Join(t.TempDir(), "known_hosts")
	if _, err := Pin(path, []byte(oldLine), oldKey.Fingerprint); err != nil {
		t.Fatalf("Pin: %v", err)
	}

	active, err := StageRotation(path, []byte(newLine), newKey.Fingerprint)

	if err != nil {
		t.Fatalf("StageRotation: %v", err)
	}
	if len(active) != 2 || !active[0].Equal(oldKey) || !active[1].Equal(newKey) {
		t.Fatalf("active keys = %+v, want old then new", active)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatalf("stat pin file: %v", err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("pin file mode = %o, want 600", info.Mode().Perm())
	}
	for _, server := range []struct {
		name string
		line string
		key  HostKey
	}{
		{name: "old", line: oldLine, key: oldKey},
		{name: "new", line: newLine, key: newKey},
	} {
		matched, err := Verify(path, []byte(server.line))
		if err != nil {
			t.Fatalf("Verify(%s key): %v", server.name, err)
		}
		if !matched.Equal(server.key) {
			t.Fatalf("Verify(%s key) returned %+v, want pinned key", server.name, matched)
		}
	}
	if _, err := Verify(path, []byte(badLine)); err == nil {
		t.Fatal("Verify accepted an unpinned server key")
	} else if !strings.Contains(err.Error(), "not pinned") {
		t.Fatalf("unknown key error = %q, want not pinned", err.Error())
	}
	if _, err := Verify(path, nil); err == nil {
		t.Fatal("Verify accepted an empty server key")
	}
}

func TestStageRotationFailsClosedOnBadInputs(t *testing.T) {
	oldLine, oldKey := publicKeyMaterial(t, oldSeed)
	newLine, newKey := publicKeyMaterial(t, newSeed)
	badLine, badKey := publicKeyMaterial(t, badSeed)

	path := filepath.Join(t.TempDir(), "known_hosts")
	if _, err := Pin(path, []byte(oldLine), oldKey.Fingerprint); err != nil {
		t.Fatalf("Pin: %v", err)
	}
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read pin file: %v", err)
	}

	if _, err := StageRotation(path, []byte(newLine), badKey.Fingerprint); err == nil {
		t.Fatal("StageRotation accepted a mismatched trusted fingerprint")
	}
	if got, _ := os.ReadFile(path); !bytes.Equal(got, before) {
		t.Fatalf("failed StageRotation changed pin file to %q", got)
	}
	if _, err := StageRotation(path, []byte(oldLine), oldKey.Fingerprint); err == nil {
		t.Fatal("StageRotation accepted the already pinned key")
	}
	if _, err := StageRotation(filepath.Join(t.TempDir(), "missing"), []byte(newLine), newKey.Fingerprint); err == nil {
		t.Fatal("StageRotation accepted a missing pin file")
	}

	if _, err := StageRotation(path, []byte(newLine), newKey.Fingerprint); err != nil {
		t.Fatalf("StageRotation first stage: %v", err)
	}
	if _, err := StageRotation(path, []byte(badLine), badKey.Fingerprint); err == nil {
		t.Fatal("StageRotation added a third overlapping key")
	}
}

func TestRetireOldRemovesOldPinAndKeepsNew(t *testing.T) {
	oldLine, oldKey := publicKeyMaterial(t, oldSeed)
	newLine, newKey := publicKeyMaterial(t, newSeed)
	path := filepath.Join(t.TempDir(), "known_hosts")
	if _, err := Pin(path, []byte(oldLine), oldKey.Fingerprint); err != nil {
		t.Fatalf("Pin: %v", err)
	}
	if _, err := StageRotation(path, []byte(newLine), newKey.Fingerprint); err != nil {
		t.Fatalf("StageRotation: %v", err)
	}

	remaining, err := RetireOld(path, oldKey.Fingerprint)

	if err != nil {
		t.Fatalf("RetireOld: %v", err)
	}
	if !remaining.Equal(newKey) {
		t.Fatalf("remaining key = %+v, want new key", remaining)
	}
	loaded, err := Load(path)
	if err != nil {
		t.Fatalf("Load after retire: %v", err)
	}
	if len(loaded) != 1 || !loaded[0].Equal(newKey) {
		t.Fatalf("loaded keys after retire = %+v, want only new key", loaded)
	}
	if _, err := Verify(path, []byte(oldLine)); err == nil {
		t.Fatal("Verify still accepted the retired old host key")
	} else if !strings.Contains(err.Error(), "not pinned") {
		t.Fatalf("retired key error = %q, want not pinned", err.Error())
	}
	if _, err := Verify(path, []byte(newLine)); err != nil {
		t.Fatalf("Verify rejected the new host key after retire: %v", err)
	}
}

func TestRetireOldFailsClosedOnBadInputs(t *testing.T) {
	oldLine, oldKey := publicKeyMaterial(t, oldSeed)
	newLine, newKey := publicKeyMaterial(t, newSeed)
	_, badKey := publicKeyMaterial(t, badSeed)

	single := writePin(t, oldKey)
	if _, err := RetireOld(single, oldKey.Fingerprint); err == nil {
		t.Fatal("RetireOld removed the only pinned key")
	} else if !strings.Contains(err.Error(), "two pinned keys") {
		t.Fatalf("single-key error = %q, want two pinned keys", err.Error())
	}

	path := filepath.Join(t.TempDir(), "known_hosts")
	if _, err := Pin(path, []byte(oldLine), oldKey.Fingerprint); err != nil {
		t.Fatalf("Pin: %v", err)
	}
	if _, err := StageRotation(path, []byte(newLine), newKey.Fingerprint); err != nil {
		t.Fatalf("StageRotation: %v", err)
	}
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read pin file: %v", err)
	}

	if _, err := RetireOld(path, badKey.Fingerprint); err == nil {
		t.Fatal("RetireOld removed a key that is not pinned")
	} else if !strings.Contains(err.Error(), "not pinned") {
		t.Fatalf("unknown retire error = %q, want not pinned", err.Error())
	}
	if _, err := RetireOld(path, "not-a-fingerprint"); err == nil {
		t.Fatal("RetireOld accepted a malformed fingerprint")
	}
	if got, _ := os.ReadFile(path); !bytes.Equal(got, before) {
		t.Fatalf("failed RetireOld changed pin file to %q", got)
	}
}

func TestLoadPublicKeyFileRejectsMissingAndOversizedFiles(t *testing.T) {
	dir := t.TempDir()
	line, _ := publicKeyMaterial(t, oldSeed)
	valid := filepath.Join(dir, "host.pub")
	if err := os.WriteFile(valid, []byte(line+"\n"), 0o644); err != nil {
		t.Fatalf("write public key: %v", err)
	}
	data, err := LoadPublicKeyFile(valid)
	if err != nil {
		t.Fatalf("LoadPublicKeyFile: %v", err)
	}
	if strings.TrimSpace(string(data)) != line {
		t.Fatalf("loaded public key = %q, want %q", data, line)
	}
	if _, err := LoadPublicKeyFile(filepath.Join(dir, "missing.pub")); err == nil {
		t.Fatal("LoadPublicKeyFile accepted a missing file")
	}
	big := filepath.Join(dir, "big.pub")
	if err := os.WriteFile(big, bytes.Repeat([]byte("a"), maxPublicKeyBytes+1), 0o644); err != nil {
		t.Fatalf("write big public key: %v", err)
	}
	if _, err := LoadPublicKeyFile(big); err == nil {
		t.Fatal("LoadPublicKeyFile accepted an oversized file")
	} else if !strings.Contains(err.Error(), "exceeds") {
		t.Fatalf("oversized error = %q, want exceeds", err.Error())
	}
}
