package localca

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
)

const (
	stateFileName      = "ca-state.json"
	maxActiveCAs       = 8
	maxRevokedCAHashes = 64
)

var (
	revokedFingerprintPattern = regexp.MustCompile(`^sha256:[0-9a-f]{64}$`)
	caIDPattern               = regexp.MustCompile(`^dir-local-ca-([1-9][0-9]*)$`)
	stateFieldNames           = []string{"nextCaNumber", "activeCas", "revokedCaFingerprints"}
	stateCAFieldNames         = []string{"id", "certificateFile", "privateKeyFile"}
)

type persistedCAState struct {
	NextCaNumber          int                `json:"nextCaNumber"`
	ActiveCAs             []persistedCAEntry `json:"activeCas"`
	RevokedCaFingerprints []string           `json:"revokedCaFingerprints"`
}

type persistedCAEntry struct {
	ID              string `json:"id"`
	CertificateFile string `json:"certificateFile"`
	PrivateKeyFile  string `json:"privateKeyFile"`
}

func loadAuthority(dir string) (*Authority, error) {
	statePath := filepath.Join(dir, stateFileName)
	info, err := os.Lstat(statePath)
	if err != nil {
		return nil, fmt.Errorf("inspect CA state: %w", err)
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
		return nil, errors.New("CA state file must be a regular non-symlink file")
	}
	data, err := os.ReadFile(statePath)
	if err != nil {
		return nil, fmt.Errorf("read CA state: %w", err)
	}
	persisted, err := decodeCAState(data)
	if err != nil {
		return nil, err
	}
	active, err := loadActiveCAs(dir, persisted)
	if err != nil {
		return nil, err
	}
	return &Authority{
		dir:          dir,
		active:       active,
		revoked:      persisted.RevokedCaFingerprints,
		nextCaNumber: persisted.NextCaNumber,
	}, nil
}

func decodeCAState(data []byte) (persistedCAState, error) {
	fields, err := decodeExactFields(data, stateFieldNames)
	if err != nil {
		return persistedCAState{}, fmt.Errorf("CA state: %w", err)
	}
	var state persistedCAState
	var nextCaNumber int
	if err := decodeField(fields, "nextCaNumber", &nextCaNumber); err != nil {
		return persistedCAState{}, fmt.Errorf("CA state: %w", err)
	}
	if nextCaNumber < 1 {
		return persistedCAState{}, errors.New("CA state nextCaNumber must be positive")
	}
	state.NextCaNumber = nextCaNumber
	entries, err := decodeActiveCAs(mustField(fields, "activeCas"))
	if err != nil {
		return persistedCAState{}, err
	}
	state.ActiveCAs = entries
	revoked, err := decodeRevokedFingerprints(mustField(fields, "revokedCaFingerprints"))
	if err != nil {
		return persistedCAState{}, err
	}
	state.RevokedCaFingerprints = revoked
	return state, nil
}

func decodeActiveCAs(raw json.RawMessage) ([]persistedCAEntry, error) {
	if isNull(raw) {
		return nil, errors.New("CA state activeCas must be an array")
	}
	var rawEntries []json.RawMessage
	if err := json.Unmarshal(raw, &rawEntries); err != nil {
		return nil, fmt.Errorf("CA state activeCas: %w", err)
	}
	if len(rawEntries) > maxActiveCAs {
		return nil, fmt.Errorf("CA state has more than %d active CAs", maxActiveCAs)
	}
	entries := make([]persistedCAEntry, 0, len(rawEntries))
	for index, rawEntry := range rawEntries {
		fields, err := decodeExactFields(rawEntry, stateCAFieldNames)
		if err != nil {
			return nil, fmt.Errorf("CA state activeCas[%d]: %w", index, err)
		}
		var entry persistedCAEntry
		if err := decodeField(fields, "id", &entry.ID); err != nil {
			return nil, err
		}
		if !isValidCAID(entry.ID) {
			return nil, fmt.Errorf("CA state activeCas[%d].id is invalid", index)
		}
		if err := decodeField(fields, "certificateFile", &entry.CertificateFile); err != nil {
			return nil, err
		}
		if err := decodeField(fields, "privateKeyFile", &entry.PrivateKeyFile); err != nil {
			return nil, err
		}
		if !isSafeBaseName(entry.CertificateFile) || !isSafeBaseName(entry.PrivateKeyFile) {
			return nil, fmt.Errorf("CA state activeCas[%d] file names must be base names", index)
		}
		entries = append(entries, entry)
	}
	return entries, nil
}

func decodeRevokedFingerprints(raw json.RawMessage) ([]string, error) {
	if isNull(raw) {
		return nil, errors.New("CA state revokedCaFingerprints must be an array")
	}
	var revoked []string
	if err := json.Unmarshal(raw, &revoked); err != nil {
		return nil, fmt.Errorf("CA state revokedCaFingerprints: %w", err)
	}
	if len(revoked) > maxRevokedCAHashes {
		return nil, fmt.Errorf("CA state has more than %d revoked CA fingerprints", maxRevokedCAHashes)
	}
	seen := make(map[string]bool, len(revoked))
	for index, fp := range revoked {
		if !revokedFingerprintPattern.MatchString(fp) {
			return nil, fmt.Errorf("CA state revokedCaFingerprints[%d] is invalid", index)
		}
		if seen[fp] {
			return nil, fmt.Errorf("CA state has duplicate revoked CA fingerprint %s", fp)
		}
		seen[fp] = true
	}
	if revoked == nil {
		revoked = []string{}
	}
	return revoked, nil
}

func loadActiveCAs(dir string, persisted persistedCAState) ([]activeCA, error) {
	revokedSet := make(map[string]bool, len(persisted.RevokedCaFingerprints))
	for _, fp := range persisted.RevokedCaFingerprints {
		revokedSet[fp] = true
	}
	seenIDs := make(map[string]bool, len(persisted.ActiveCAs))
	seenFingerprints := make(map[string]bool, len(persisted.ActiveCAs))
	active := make([]activeCA, 0, len(persisted.ActiveCAs))
	for _, entry := range persisted.ActiveCAs {
		if seenIDs[entry.ID] {
			return nil, fmt.Errorf("CA state has duplicate active CA id %q", entry.ID)
		}
		seenIDs[entry.ID] = true
		if caNumber(entry.ID) >= persisted.NextCaNumber {
			return nil, fmt.Errorf("CA state active CA %q is not below nextCaNumber", entry.ID)
		}
		certPath := filepath.Join(dir, entry.CertificateFile)
		keyPath := filepath.Join(dir, entry.PrivateKeyFile)
		loaded, err := loadActiveCA(entry.ID, certPath, keyPath)
		if err != nil {
			return nil, err
		}
		fp := fingerprint(loaded.cert.Raw)
		if seenFingerprints[fp] {
			return nil, fmt.Errorf("CA state has duplicate active CA fingerprint %s", fp)
		}
		seenFingerprints[fp] = true
		if revokedSet[fp] {
			return nil, fmt.Errorf("CA state lists active CA %q as revoked", entry.ID)
		}
		active = append(active, loaded)
	}
	return active, nil
}

func saveCAState(dir string, active []activeCA, revoked []string, nextCaNumber int) error {
	state := persistedCAState{
		NextCaNumber:          nextCaNumber,
		ActiveCAs:             make([]persistedCAEntry, 0, len(active)),
		RevokedCaFingerprints: append([]string{}, revoked...),
	}
	if state.RevokedCaFingerprints == nil {
		state.RevokedCaFingerprints = []string{}
	}
	for _, entry := range active {
		state.ActiveCAs = append(state.ActiveCAs, persistedCAEntry{
			ID:              entry.id,
			CertificateFile: filepath.Base(entry.certPath),
			PrivateKeyFile:  filepath.Base(entry.keyPath),
		})
	}
	rendered, err := json.MarshalIndent(state, "", "  ")
	if err != nil {
		return fmt.Errorf("render CA state: %w", err)
	}
	if err := writeFileAtomic(filepath.Join(dir, stateFileName), append(rendered, '\n'), 0o600); err != nil {
		return fmt.Errorf("write CA state: %w", err)
	}
	return nil
}

func appendRevoked(existing []string, fingerprint string) ([]string, error) {
	if !revokedFingerprintPattern.MatchString(fingerprint) {
		return nil, fmt.Errorf("invalid revoked CA fingerprint %q", fingerprint)
	}
	for _, current := range existing {
		if current == fingerprint {
			return existing, nil
		}
	}
	return append(append([]string{}, existing...), fingerprint), nil
}

func fingerprint(data []byte) string {
	digest := sha256.Sum256(data)
	return "sha256:" + hex.EncodeToString(digest[:])
}

func isValidCAID(id string) bool {
	return caIDPattern.MatchString(id)
}

func caNumber(id string) int {
	matches := caIDPattern.FindStringSubmatch(id)
	if len(matches) != 2 {
		return 0
	}
	number, err := strconv.Atoi(matches[1])
	if err != nil {
		return 0
	}
	return number
}

func isSafeBaseName(name string) bool {
	if name == "" || name == "." || name == ".." || strings.ContainsRune(name, 0) {
		return false
	}
	return filepath.Base(name) == name
}

func decodeExactFields(data []byte, required []string) (map[string]json.RawMessage, error) {
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(data, &fields); err != nil {
		return nil, err
	}
	if fields == nil {
		return nil, errors.New("expected a JSON object")
	}
	if len(fields) != len(required) {
		return nil, errors.New("object has missing or unknown fields")
	}
	for _, name := range required {
		if _, ok := fields[name]; !ok {
			return nil, fmt.Errorf("missing field %q", name)
		}
	}
	return fields, nil
}

func mustField(fields map[string]json.RawMessage, name string) json.RawMessage {
	return fields[name]
}

func decodeField(fields map[string]json.RawMessage, name string, dest any) error {
	raw, ok := fields[name]
	if !ok {
		return fmt.Errorf("missing field %q", name)
	}
	if isNull(raw) {
		return fmt.Errorf("field %q must not be null", name)
	}
	if err := json.Unmarshal(raw, dest); err != nil {
		return fmt.Errorf("field %q: %w", name, err)
	}
	return nil
}

func isNull(raw json.RawMessage) bool {
	return strings.TrimSpace(string(raw)) == "null"
}
