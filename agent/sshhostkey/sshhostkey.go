// Package sshhostkey pins and rotates the SSH server host key in a dedicated
// client known_hosts file. It verifies OpenSSH ed25519 public keys and
// SHA256 fingerprints out-of-band, fails closed on unknown or changed keys,
// and never touches sshd configuration or restarts sshd.
package sshhostkey

import (
	"bytes"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

const (
	// Alias is the fixed HostKeyAlias for the pinned phone SSH service.
	Alias = "phone-router-ssh"
	// KeyType is the only accepted host-key type for the pinned identity.
	KeyType = "ssh-ed25519"

	maxPublicKeyBytes = 16 << 10
	maxPinFileBytes   = 16 << 10
	maxPinnedKeys     = 2
	ed25519KeyBytes   = 32
	privateKeyMarker  = "PRIVATE KEY"
)

var fingerprintPattern = regexp.MustCompile(`^SHA256:[A-Za-z0-9+/]{43}$`)

// HostKey is a parsed OpenSSH ed25519 public host key.
type HostKey struct {
	Type        string
	Blob        []byte
	Encoded     string
	Fingerprint string
}

// Equal reports whether two host keys have the same key material.
func (k HostKey) Equal(other HostKey) bool {
	return k.Type == other.Type &&
		len(k.Blob) == len(other.Blob) &&
		subtle.ConstantTimeCompare(k.Blob, other.Blob) == 1
}

// ParsePublicKey parses exactly one OpenSSH ed25519 public key line and
// computes its OpenSSH SHA256 fingerprint.
func ParsePublicKey(data []byte) (HostKey, error) {
	if len(data) == 0 {
		return HostKey{}, errors.New("public key is empty")
	}
	if len(data) > maxPublicKeyBytes {
		return HostKey{}, fmt.Errorf("public key exceeds %d bytes", maxPublicKeyBytes)
	}
	if hasControlBytes(data) {
		return HostKey{}, errors.New("public key contains control characters")
	}
	if containsPrivateKey(data) {
		return HostKey{}, errors.New("public key contains private-key material")
	}
	line := ""
	for _, raw := range strings.Split(string(data), "\n") {
		trimmed := strings.Trim(raw, " \t")
		if trimmed == "" {
			continue
		}
		if line != "" {
			return HostKey{}, errors.New("public key must contain one public key line")
		}
		line = trimmed
	}
	if line == "" {
		return HostKey{}, errors.New("public key is empty")
	}
	fields := strings.Fields(line)
	if len(fields) < 2 {
		return HostKey{}, errors.New("public key line must be '<type> <base64>'")
	}
	if fields[0] != KeyType {
		return HostKey{}, fmt.Errorf("public key type %q must be %q", fields[0], KeyType)
	}
	return parseKeyBlob(fields[1])
}

// LoadPublicKeyFile reads a bounded regular public-key file.
func LoadPublicKeyFile(path string) ([]byte, error) {
	return readRegularFile(path, maxPublicKeyBytes, "public key file")
}

// ValidateFingerprint checks the OpenSSH SHA256 fingerprint format.
func ValidateFingerprint(fingerprint string) error {
	if !fingerprintPattern.MatchString(fingerprint) {
		return fmt.Errorf(
			"fingerprint %q must be SHA256:<43 base64 characters without padding>",
			fingerprint)
	}
	return nil
}

// CheckFingerprint verifies a parsed key against a trusted-channel pin.
func CheckFingerprint(key HostKey, expected string) error {
	if err := ValidateFingerprint(expected); err != nil {
		return err
	}
	if subtle.ConstantTimeCompare([]byte(key.Fingerprint), []byte(expected)) != 1 {
		return fmt.Errorf(
			"fingerprint mismatch: key %s does not match trusted fingerprint %s",
			key.Fingerprint,
			expected)
	}
	return nil
}

// FormatLine renders one pin line for the fixed HostKeyAlias.
func FormatLine(key HostKey) string {
	return Alias + " " + key.Type + " " + key.Encoded
}

// Load reads and validates a dedicated mode 0600 known_hosts pin file.
func Load(path string) ([]HostKey, error) {
	data, err := readRegularFile(path, maxPinFileBytes, "known_hosts file")
	if err != nil {
		return nil, err
	}
	info, err := os.Lstat(path)
	if err != nil {
		return nil, fmt.Errorf("known_hosts file %s: %w", path, err)
	}
	if info.Mode().Perm() != 0o600 {
		return nil, fmt.Errorf(
			"known_hosts file %s mode must be 0600, got %04o",
			path,
			info.Mode().Perm())
	}
	if len(data) == 0 {
		return nil, errors.New("known_hosts file is empty")
	}
	if hasControlBytes(data) {
		return nil, errors.New("known_hosts file contains control characters")
	}
	if containsPrivateKey(data) {
		return nil, errors.New("known_hosts file contains private-key material")
	}
	var keys []HostKey
	for index, raw := range strings.Split(string(data), "\n") {
		line := strings.Trim(raw, " \t")
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, "#") {
			return nil, fmt.Errorf("known_hosts line %d: unexpected comment line", index+1)
		}
		key, err := parseKnownHostsLine(line)
		if err != nil {
			return nil, fmt.Errorf("known_hosts line %d: %w", index+1, err)
		}
		for _, existing := range keys {
			if existing.Equal(key) {
				return nil, fmt.Errorf("known_hosts line %d: duplicate pinned key", index+1)
			}
		}
		if len(keys) >= maxPinnedKeys {
			return nil, fmt.Errorf(
				"known_hosts file has more than %d pinned keys (at most %d)",
				maxPinnedKeys,
				maxPinnedKeys)
		}
		keys = append(keys, key)
	}
	if len(keys) == 0 {
		return nil, errors.New("known_hosts file is empty")
	}
	return keys, nil
}

func parseKnownHostsLine(line string) (HostKey, error) {
	fields := strings.Fields(line)
	if len(fields) < 3 {
		return HostKey{}, errors.New("malformed known_hosts line")
	}
	if fields[0] != Alias {
		return HostKey{}, fmt.Errorf("known_hosts host alias %q must be %q", fields[0], Alias)
	}
	if fields[1] != KeyType {
		return HostKey{}, fmt.Errorf("known_hosts key type %q must be %q", fields[1], KeyType)
	}
	return parseKeyBlob(fields[2])
}

// Pin writes the initial out-of-band pin to a new mode 0600 known_hosts file.
// It requires the trusted-channel fingerprint and refuses to overwrite.
func Pin(path string, publicKey []byte, expectedFingerprint string) (HostKey, error) {
	key, err := ParsePublicKey(publicKey)
	if err != nil {
		return HostKey{}, err
	}
	if err := CheckFingerprint(key, expectedFingerprint); err != nil {
		return HostKey{}, err
	}
	if _, err := os.Lstat(path); err == nil {
		return HostKey{}, fmt.Errorf("known_hosts pin file %s already exists", path)
	} else if !errors.Is(err, os.ErrNotExist) {
		return HostKey{}, fmt.Errorf("known_hosts pin file %s: %w", path, err)
	}
	if err := writeNewPinFile(path, []HostKey{key}); err != nil {
		return HostKey{}, err
	}
	return key, nil
}

// Verify loads the pin file and matches a server host key against it.
func Verify(path string, serverKey []byte) (HostKey, error) {
	observed, err := ParsePublicKey(serverKey)
	if err != nil {
		return HostKey{}, err
	}
	keys, err := Load(path)
	if err != nil {
		return HostKey{}, err
	}
	for _, key := range keys {
		if key.Equal(observed) {
			return key, nil
		}
	}
	return HostKey{}, fmt.Errorf(
		"server host key %s is not pinned for %s",
		observed.Fingerprint,
		Alias)
}

// StageRotation adds a new out-of-band verified host key beside the current
// pin for an overlapping manual rotation.
func StageRotation(path string, publicKey []byte, expectedFingerprint string) ([]HostKey, error) {
	newKey, err := ParsePublicKey(publicKey)
	if err != nil {
		return nil, err
	}
	if err := CheckFingerprint(newKey, expectedFingerprint); err != nil {
		return nil, err
	}
	existing, err := Load(path)
	if err != nil {
		return nil, err
	}
	if len(existing) != 1 {
		return nil, fmt.Errorf(
			"known_hosts file %s already has an overlapping rotation with %d pinned keys",
			path,
			len(existing))
	}
	if existing[0].Equal(newKey) {
		return nil, errors.New("new host key matches the existing pinned key")
	}
	active := []HostKey{existing[0], newKey}
	if err := replacePinFile(path, active); err != nil {
		return nil, err
	}
	return active, nil
}

// RetireOld removes the old pin after every client has the new key, leaving
// exactly one pinned key. It refuses to remove the last pinned key.
func RetireOld(path string, oldFingerprint string) (HostKey, error) {
	if err := ValidateFingerprint(oldFingerprint); err != nil {
		return HostKey{}, err
	}
	existing, err := Load(path)
	if err != nil {
		return HostKey{}, err
	}
	if len(existing) != 2 {
		return HostKey{}, fmt.Errorf(
			"retire-old requires two pinned keys from an overlapping rotation, got %d",
			len(existing))
	}
	retireIndex := -1
	for index, key := range existing {
		if err := CheckFingerprint(key, oldFingerprint); err == nil {
			retireIndex = index
			break
		}
	}
	if retireIndex < 0 {
		return HostKey{}, fmt.Errorf(
			"old host key fingerprint %s is not pinned in %s",
			oldFingerprint,
			path)
	}
	remaining := existing[1-retireIndex]
	if err := replacePinFile(path, []HostKey{remaining}); err != nil {
		return HostKey{}, err
	}
	return remaining, nil
}

func parseKeyBlob(encoded string) (HostKey, error) {
	if encoded == "" {
		return HostKey{}, errors.New("public key base64 is empty")
	}
	blob, err := base64.StdEncoding.DecodeString(encoded)
	if err != nil {
		return HostKey{}, fmt.Errorf("public key base64: %w", err)
	}
	if base64.StdEncoding.EncodeToString(blob) != encoded {
		return HostKey{}, errors.New("public key base64 is not canonical")
	}
	algorithm, offset, err := readSSHString(blob, 0)
	if err != nil {
		return HostKey{}, fmt.Errorf("ssh-ed25519 key blob: %w", err)
	}
	if string(algorithm) != KeyType {
		return HostKey{}, fmt.Errorf("key blob type %q must be %q", algorithm, KeyType)
	}
	publicKey, offset, err := readSSHString(blob, offset)
	if err != nil {
		return HostKey{}, fmt.Errorf("ssh-ed25519 key blob: %w", err)
	}
	if len(publicKey) != ed25519KeyBytes {
		return HostKey{}, fmt.Errorf(
			"ssh-ed25519 public key must be %d bytes, got %d",
			ed25519KeyBytes,
			len(publicKey))
	}
	if offset != len(blob) {
		return HostKey{}, errors.New("public key blob has trailing bytes")
	}
	digest := sha256.Sum256(blob)
	return HostKey{
		Type:        KeyType,
		Blob:        append([]byte(nil), blob...),
		Encoded:     encoded,
		Fingerprint: "SHA256:" + base64.RawStdEncoding.EncodeToString(digest[:]),
	}, nil
}

func readSSHString(blob []byte, offset int) ([]byte, int, error) {
	if offset < 0 || offset+4 > len(blob) {
		return nil, offset, errors.New("truncated string length")
	}
	length := int(binary.BigEndian.Uint32(blob[offset : offset+4]))
	offset += 4
	if length < 0 || length > len(blob)-offset {
		return nil, offset, errors.New("truncated string value")
	}
	return blob[offset : offset+length], offset + length, nil
}

func readRegularFile(path string, limit int, label string) ([]byte, error) {
	info, err := os.Lstat(path)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return nil, fmt.Errorf("%s %s is missing: %w", label, path, err)
		}
		return nil, fmt.Errorf("%s %s: %w", label, path, err)
	}
	if !info.Mode().IsRegular() {
		return nil, fmt.Errorf("%s %s must be a regular file", label, path)
	}
	if info.Size() > int64(limit) {
		return nil, fmt.Errorf("%s %s exceeds %d bytes", label, path, limit)
	}
	file, err := os.Open(path)
	if err != nil {
		return nil, fmt.Errorf("%s %s: %w", label, path, err)
	}
	defer file.Close()
	data, err := io.ReadAll(io.LimitReader(file, int64(limit)+1))
	if err != nil {
		return nil, fmt.Errorf("read %s %s: %w", label, path, err)
	}
	if len(data) > limit {
		return nil, fmt.Errorf("%s %s exceeds %d bytes", label, path, limit)
	}
	return data, nil
}

func writeNewPinFile(path string, keys []HostKey) error {
	file, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return fmt.Errorf("create known_hosts pin file %s: %w", path, err)
	}
	created := file.Name()
	if err := writePinContents(file, keys); err != nil {
		file.Close()
		_ = os.Remove(created)
		return err
	}
	if err := file.Close(); err != nil {
		_ = os.Remove(created)
		return fmt.Errorf("close known_hosts pin file %s: %w", path, err)
	}
	if err := os.Chmod(path, 0o600); err != nil {
		return fmt.Errorf("chmod known_hosts pin file %s: %w", path, err)
	}
	return nil
}

func replacePinFile(path string, keys []HostKey) error {
	info, err := os.Lstat(path)
	if err != nil {
		return fmt.Errorf("known_hosts pin file %s: %w", path, err)
	}
	if !info.Mode().IsRegular() {
		return fmt.Errorf("known_hosts pin file %s must be a regular file", path)
	}
	temp, err := os.CreateTemp(filepath.Dir(path), ".phone-router-known-hosts-*")
	if err != nil {
		return fmt.Errorf("create replacement known_hosts file: %w", err)
	}
	tempName := temp.Name()
	if err := temp.Chmod(0o600); err != nil {
		temp.Close()
		_ = os.Remove(tempName)
		return fmt.Errorf("chmod replacement known_hosts file: %w", err)
	}
	if err := writePinContents(temp, keys); err != nil {
		temp.Close()
		_ = os.Remove(tempName)
		return err
	}
	if err := temp.Close(); err != nil {
		_ = os.Remove(tempName)
		return fmt.Errorf("close replacement known_hosts file: %w", err)
	}
	if err := os.Rename(tempName, path); err != nil {
		_ = os.Remove(tempName)
		return fmt.Errorf("replace known_hosts file %s: %w", path, err)
	}
	return nil
}

func writePinContents(file *os.File, keys []HostKey) error {
	var content bytes.Buffer
	for _, key := range keys {
		content.WriteString(FormatLine(key))
		content.WriteString("\n")
	}
	if _, err := file.Write(content.Bytes()); err != nil {
		return fmt.Errorf("write known_hosts pin file: %w", err)
	}
	if err := file.Sync(); err != nil {
		return fmt.Errorf("sync known_hosts pin file: %w", err)
	}
	return nil
}

func containsPrivateKey(data []byte) bool {
	return bytes.Contains(bytes.ToUpper(data), []byte(privateKeyMarker))
}

func hasControlBytes(data []byte) bool {
	for _, value := range data {
		if value < 0x20 && value != '\n' && value != '\t' {
			return true
		}
		if value == 0x7f {
			return true
		}
	}
	return false
}
