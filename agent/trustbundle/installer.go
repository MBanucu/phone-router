package trustbundle

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const (
	stateFileName    = "state.json"
	activeCAFileName = "active-ca.pem"
	defaultTimeout   = 15 * time.Second
)

var stateFields = []string{
	"generation",
	"envelopeSha256",
	"expiresAt",
	"revokedCaFingerprints",
}

// Installer fetches, verifies and installs a signed trust bundle. It keeps the
// accepted generation, envelope digest, expiry and permanent revoked CA deny
// list in StateDir, and atomically replaces public CA files.
type Installer struct {
	StateDir         string
	SystemBundleFile string
	BaseBundleFile   string
	Pins             []string
	Client           *http.Client
	Now              func() time.Time
}

// Result describes one installer run.
type Result struct {
	Generation   int64
	ActiveCAs    int
	RevokedCAs   int
	Changed      bool
	ActiveCAFile string
}

type persistedState struct {
	Generation            int64
	EnvelopeSHA256        string
	ExpiresAt             time.Time
	RevokedCaFingerprints []string
}

// Fetch reads one trust bundle envelope with no redirects and a 64 KiB bound.
func Fetch(ctx context.Context, client *http.Client, bundleURL string) ([]byte, error) {
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, bundleURL, nil)
	if err != nil {
		return nil, fmt.Errorf("build trust bundle request: %w", err)
	}
	base := http.Client{Timeout: defaultTimeout}
	if client != nil {
		base = *client
		if base.Timeout == 0 {
			base.Timeout = defaultTimeout
		}
	}
	base.CheckRedirect = func(*http.Request, []*http.Request) error {
		return errors.New("trust bundle redirect is not allowed")
	}
	response, err := base.Do(request)
	if err != nil {
		return nil, fmt.Errorf("fetch trust bundle: %w", err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("fetch trust bundle: unexpected HTTP status %d", response.StatusCode)
	}
	data, err := io.ReadAll(io.LimitReader(response.Body, MaxEnvelopeBytes+1))
	if err != nil {
		return nil, fmt.Errorf("read trust bundle: %w", err)
	}
	if len(data) > MaxEnvelopeBytes {
		return nil, fmt.Errorf("trust bundle exceeds %d bytes", MaxEnvelopeBytes)
	}
	return data, nil
}

// Run fetches and verifies the bundle from bundleURL and installs its active CA
// set. On failure it keeps a previous unexpired state unchanged; if the
// accepted state is expired, it clears directory CAs fail-closed.
func (i Installer) Run(ctx context.Context, bundleURL string) (Result, error) {
	if err := validateStateDir(i.StateDir); err != nil {
		return Result{}, err
	}
	if err := ValidatePins(i.Pins); err != nil {
		return Result{}, err
	}
	if err := os.MkdirAll(i.StateDir, 0o700); err != nil {
		return Result{}, fmt.Errorf("create trust state directory: %w", err)
	}
	now := i.now()
	state, exists, err := loadState(i.stateFile())
	if err != nil {
		return Result{}, err
	}
	envelope, err := Fetch(ctx, i.Client, bundleURL)
	if err != nil {
		return Result{}, i.expireIfNeeded(state, exists, now, err)
	}
	bundle, err := Verify(envelope, i.Pins, now)
	if err != nil {
		return Result{}, i.expireIfNeeded(state, exists, now, err)
	}
	result, err := i.apply(bundle, state, exists)
	if err != nil {
		return Result{}, i.expireIfNeeded(state, exists, now, err)
	}
	return result, nil
}

func (i Installer) apply(bundle Bundle, state persistedState, exists bool) (Result, error) {
	result := Result{
		Generation:   bundle.Generation,
		ActiveCAs:    len(bundle.CAs),
		RevokedCAs:   len(state.RevokedCaFingerprints),
		ActiveCAFile: i.activeCAFile(),
	}
	switch {
	case exists && bundle.Generation < state.Generation:
		return Result{}, fmt.Errorf(
			"trust bundle generation %d is lower than accepted generation %d",
			bundle.Generation, state.Generation)
	case exists && bundle.Generation == state.Generation:
		if !sameFingerprint(bundle.digest, state.EnvelopeSHA256) {
			return Result{}, fmt.Errorf(
				"trust bundle generation %d changed content", bundle.Generation)
		}
		if err := i.writeOutputs(bundle, state, false); err != nil {
			return Result{}, err
		}
		return result, nil
	}
	revoked, err := mergeRevoked(state.RevokedCaFingerprints, bundle.RevokedCaFingerprints)
	if err != nil {
		return Result{}, err
	}
	revokedSet := make(map[string]bool, len(revoked))
	for _, fp := range revoked {
		revokedSet[fp] = true
	}
	for _, ca := range bundle.CAs {
		if revokedSet[ca.Fingerprint] {
			return Result{}, fmt.Errorf(
				"trust bundle resurrects revoked CA fingerprint %s", ca.Fingerprint)
		}
	}
	nextState := persistedState{
		Generation:            bundle.Generation,
		EnvelopeSHA256:        bundle.digest,
		ExpiresAt:             bundle.ExpiresAt,
		RevokedCaFingerprints: revoked,
	}
	if err := i.writeOutputs(bundle, nextState, true); err != nil {
		return Result{}, err
	}
	if err := writeFileAtomic(i.stateFile(), []byte(renderState(nextState)), 0o600); err != nil {
		return Result{}, fmt.Errorf("write trust state: %w", err)
	}
	result.RevokedCAs = len(revoked)
	result.Changed = true
	return result, nil
}

func (i Installer) writeOutputs(bundle Bundle, state persistedState, replace bool) error {
	active := activeBundlePEM(bundle.CAs)
	if err := i.writeIfNeeded(i.activeCAFile(), active, replace); err != nil {
		return fmt.Errorf("write active CA file: %w", err)
	}
	if i.SystemBundleFile == "" {
		return nil
	}
	base, err := i.readBaseBundle()
	if err != nil {
		return err
	}
	combined := composeSystemBundle(base, active)
	if err := i.writeIfNeeded(i.SystemBundleFile, combined, replace); err != nil {
		return fmt.Errorf("write system CA bundle: %w", err)
	}
	return nil
}

func (i Installer) writeIfNeeded(path string, data []byte, replace bool) error {
	if !replace {
		existing, err := os.ReadFile(path)
		if err == nil && bytes.Equal(existing, data) {
			return nil
		}
	}
	return writeFileAtomic(path, data, 0o644)
}

func (i Installer) readBaseBundle() ([]byte, error) {
	if i.BaseBundleFile == "" {
		return nil, nil
	}
	data, err := os.ReadFile(i.BaseBundleFile)
	if err != nil {
		return nil, fmt.Errorf("read base CA bundle: %w", err)
	}
	return data, nil
}

func composeSystemBundle(base, active []byte) []byte {
	if len(base) == 0 {
		return append([]byte(nil), active...)
	}
	combined := append([]byte(nil), base...)
	if !bytes.HasSuffix(combined, []byte("\n")) {
		combined = append(combined, '\n')
	}
	if len(active) > 0 {
		combined = append(combined, active...)
		if !bytes.HasSuffix(combined, []byte("\n")) {
			combined = append(combined, '\n')
		}
	}
	return combined
}

func activeBundlePEM(cas []CA) []byte {
	var output []byte
	for _, ca := range cas {
		output = append(output, []byte(ca.PEM)...)
		if !bytes.HasSuffix(output, []byte("\n")) {
			output = append(output, '\n')
		}
	}
	return output
}

func (i Installer) expireIfNeeded(
	state persistedState,
	exists bool,
	now time.Time,
	cause error) error {
	if !exists || state.ExpiresAt.IsZero() || now.Before(state.ExpiresAt) {
		return cause
	}
	active := []byte{}
	_ = writeFileAtomic(i.activeCAFile(), active, 0o644)
	if i.SystemBundleFile != "" {
		if base, err := i.readBaseBundle(); err == nil {
			_ = writeFileAtomic(i.SystemBundleFile, composeSystemBundle(base, active), 0o644)
		}
	}
	return cause
}

func (i Installer) stateFile() string {
	return filepath.Join(i.StateDir, stateFileName)
}

func (i Installer) activeCAFile() string {
	return filepath.Join(i.StateDir, activeCAFileName)
}

func (i Installer) now() time.Time {
	if i.Now != nil {
		return i.Now().UTC()
	}
	return time.Now().UTC()
}

func validateStateDir(dir string) error {
	if strings.TrimSpace(dir) == "" {
		return errors.New("trust state directory is required")
	}
	if strings.ContainsRune(dir, 0) {
		return errors.New("trust state directory must not contain a NUL byte")
	}
	return nil
}

func mergeRevoked(existing, incoming []string) ([]string, error) {
	merged := make([]string, 0, len(existing)+len(incoming))
	seen := make(map[string]bool, len(existing)+len(incoming))
	for _, list := range [][]string{existing, incoming} {
		for _, fp := range list {
			if err := ValidatePin(fp); err != nil {
				return nil, fmt.Errorf("revoked CA fingerprint: %w", err)
			}
			if seen[fp] {
				continue
			}
			seen[fp] = true
			merged = append(merged, fp)
		}
	}
	return merged, nil
}

func loadState(path string) (persistedState, bool, error) {
	info, err := os.Lstat(path)
	if errors.Is(err, os.ErrNotExist) {
		return persistedState{}, false, nil
	}
	if err != nil {
		return persistedState{}, false, fmt.Errorf("inspect trust state: %w", err)
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
		return persistedState{}, false, errors.New("trust state file must be a regular non-symlink file")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return persistedState{}, false, fmt.Errorf("read trust state: %w", err)
	}
	state, err := decodeState(data)
	if err != nil {
		return persistedState{}, false, err
	}
	return state, true, nil
}

func decodeState(data []byte) (persistedState, error) {
	fields, err := decodeExactFields(data, stateFields)
	if err != nil {
		return persistedState{}, fmt.Errorf("parse trust state: %w", err)
	}
	var state persistedState
	if err := decodeField(fields, "generation", &state.Generation); err != nil {
		return persistedState{}, fmt.Errorf("trust state: %w", err)
	}
	if state.Generation < 0 {
		return persistedState{}, errors.New("trust state generation must not be negative")
	}
	var digest, expiresAt string
	if err := decodeField(fields, "envelopeSha256", &digest); err != nil {
		return persistedState{}, fmt.Errorf("trust state: %w", err)
	}
	if state.Generation > 0 {
		if err := ValidatePin(digest); err != nil {
			return persistedState{}, fmt.Errorf("trust state envelopeSha256: %w", err)
		}
	}
	if err := decodeField(fields, "expiresAt", &expiresAt); err != nil {
		return persistedState{}, fmt.Errorf("trust state: %w", err)
	}
	if expiresAt != "" {
		parsed, err := time.Parse(timestampLayout, expiresAt)
		if err != nil {
			return persistedState{}, fmt.Errorf("trust state expiresAt: %w", err)
		}
		state.ExpiresAt = parsed.UTC()
	}
	if err := decodeField(fields, "revokedCaFingerprints", &state.RevokedCaFingerprints); err != nil {
		return persistedState{}, fmt.Errorf("trust state: %w", err)
	}
	if state.RevokedCaFingerprints == nil {
		state.RevokedCaFingerprints = []string{}
	}
	for _, fp := range state.RevokedCaFingerprints {
		if err := ValidatePin(fp); err != nil {
			return persistedState{}, fmt.Errorf("trust state revoked fingerprint: %w", err)
		}
	}
	state.EnvelopeSHA256 = digest
	return state, nil
}

func renderState(state persistedState) string {
	expiresAt := ""
	if !state.ExpiresAt.IsZero() {
		expiresAt = state.ExpiresAt.UTC().Format(timestampLayout)
	}
	revoked := state.RevokedCaFingerprints
	if revoked == nil {
		revoked = []string{}
	}
	document := struct {
		Generation            int64    `json:"generation"`
		EnvelopeSHA256        string   `json:"envelopeSha256"`
		ExpiresAt             string   `json:"expiresAt"`
		RevokedCaFingerprints []string `json:"revokedCaFingerprints"`
	}{
		Generation:            state.Generation,
		EnvelopeSHA256:        state.EnvelopeSHA256,
		ExpiresAt:             expiresAt,
		RevokedCaFingerprints: revoked,
	}
	rendered, err := json.MarshalIndent(document, "", "  ")
	if err != nil {
		panic("trustbundle: render trust state: " + err.Error())
	}
	return string(rendered) + "\n"
}

func writeFileAtomic(path string, data []byte, mode os.FileMode) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	temp, err := os.CreateTemp(dir, "."+filepath.Base(path)+".tmp-*")
	if err != nil {
		return err
	}
	tempPath := temp.Name()
	cleanup := true
	defer func() {
		if cleanup {
			_ = os.Remove(tempPath)
		}
	}()
	if err := temp.Chmod(mode); err != nil {
		_ = temp.Close()
		return err
	}
	if _, err := temp.Write(data); err != nil {
		_ = temp.Close()
		return err
	}
	if err := temp.Sync(); err != nil {
		_ = temp.Close()
		return err
	}
	if err := temp.Close(); err != nil {
		return err
	}
	if err := os.Rename(tempPath, path); err != nil {
		return err
	}
	cleanup = false
	return nil
}
