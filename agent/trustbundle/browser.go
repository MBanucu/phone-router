package trustbundle

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

const (
	browserVerifyTimeout = 10 * time.Second
	maxTrustStoreBytes   = 4 << 20
)

// BrowserVerifyOptions describes one browser-style trust check for a .dir
// HTTPS endpoint.
type BrowserVerifyOptions struct {
	Name     string
	Address  string
	CAFile   string
	StateDir string
	Now      func() time.Time
}

// BrowserVerifyResult describes a successful browser trust verification.
type BrowserVerifyResult struct {
	Name              string
	Address           string
	LeafFingerprint   string
	IssuerFingerprint string
	LeafExpiresAt     time.Time
	StateChecked      bool
}

// VerifyBrowserTrust checks that a TLS server for Name is trusted like a
// browser would trust it: the certificate chain must verify against CAFile,
// and when StateDir is set it must be issued by an active CA from the verified
// trust state with no revoked CA still trusted.
func VerifyBrowserTrust(
	ctx context.Context,
	options BrowserVerifyOptions,
) (BrowserVerifyResult, error) {
	name, err := normalizeDirectoryName(options.Name)
	if err != nil {
		return BrowserVerifyResult{}, err
	}
	address, err := normalizeVerifyAddress(options.Address)
	if err != nil {
		return BrowserVerifyResult{}, err
	}
	now := time.Now().UTC()
	if options.Now != nil {
		now = options.Now().UTC()
	}
	storeCAs, roots, err := loadTrustStoreCAs(options.CAFile)
	if err != nil {
		return BrowserVerifyResult{}, err
	}
	var active, revoked map[string]bool
	stateChecked := strings.TrimSpace(options.StateDir) != ""
	if stateChecked {
		active, revoked, err = checkTrustState(options.StateDir, storeCAs, now)
		if err != nil {
			return BrowserVerifyResult{}, err
		}
	}
	verifyCtx, cancel := context.WithTimeout(ctx, browserVerifyTimeout)
	defer cancel()
	conn, err := dialVerifiedTLS(verifyCtx, name, address, roots)
	if err != nil {
		return BrowserVerifyResult{}, err
	}
	defer conn.Close()
	chain, err := selectVerifiedChain(conn.ConnectionState().VerifiedChains, active, revoked)
	if err != nil {
		return BrowserVerifyResult{}, fmt.Errorf("verify TLS for %s at %s: %w", name, address, err)
	}
	leaf := chain[0]
	issuer := chain[len(chain)-1]
	return BrowserVerifyResult{
		Name:              name,
		Address:           address,
		LeafFingerprint:   fingerprint(leaf.Raw),
		IssuerFingerprint: fingerprint(issuer.Raw),
		LeafExpiresAt:     leaf.NotAfter.UTC(),
		StateChecked:      stateChecked,
	}, nil
}

func normalizeDirectoryName(raw string) (string, error) {
	if raw == "" {
		return "", errors.New("directory name is required")
	}
	if len(raw) > 253 {
		return "", errors.New("directory name must be at most 253 characters")
	}
	if containsControlOrSpace(raw) {
		return "", errors.New("directory name must not contain whitespace or control characters")
	}
	lower := strings.ToLower(strings.TrimSuffix(raw, "."))
	if !strings.HasSuffix(lower, ".dir") || lower == ".dir" {
		return "", fmt.Errorf("directory name %q must end with .dir", raw)
	}
	for _, label := range strings.Split(lower, ".") {
		if err := validateDNSLabel(label, raw); err != nil {
			return "", err
		}
	}
	return lower, nil
}

func validateDNSLabel(label, original string) error {
	if len(label) == 0 || len(label) > 63 {
		return fmt.Errorf("directory name has an invalid label: %q", original)
	}
	if label[0] == '-' || label[len(label)-1] == '-' {
		return fmt.Errorf("directory name has a label starting or ending with '-': %q", original)
	}
	for index := 0; index < len(label); index++ {
		character := label[index]
		allowed := (character >= 'a' && character <= 'z') ||
			(character >= '0' && character <= '9') ||
			character == '-'
		if !allowed {
			return fmt.Errorf("directory name has an invalid character: %q", original)
		}
	}
	return nil
}

func normalizeVerifyAddress(raw string) (string, error) {
	if strings.TrimSpace(raw) == "" {
		return "", errors.New("connect address is required")
	}
	if containsControlOrSpace(raw) {
		return "", errors.New("connect address must not contain whitespace or control characters")
	}
	host, port, err := net.SplitHostPort(raw)
	if err != nil || host == "" {
		return "", fmt.Errorf("connect address must be host:port: %q", raw)
	}
	portNumber, err := parsePort(port)
	if err != nil {
		return "", fmt.Errorf("connect address %q: %w", raw, err)
	}
	return net.JoinHostPort(host, strconv.Itoa(portNumber)), nil
}

func parsePort(raw string) (int, error) {
	if raw == "" {
		return 0, errors.New("port is required")
	}
	for index := 0; index < len(raw); index++ {
		if raw[index] < '0' || raw[index] > '9' {
			return 0, errors.New("port must be numeric")
		}
	}
	value, err := strconv.Atoi(raw)
	if err != nil || value < 1 || value > 65535 {
		return 0, errors.New("port must be between 1 and 65535")
	}
	return value, nil
}

func containsControlOrSpace(raw string) bool {
	for _, character := range raw {
		if character <= ' ' || character == 0x7f {
			return true
		}
	}
	return false
}

func loadTrustStoreCAs(path string) ([]*x509.Certificate, *x509.CertPool, error) {
	if strings.TrimSpace(path) == "" {
		return nil, nil, errors.New("browser CA bundle file is required")
	}
	if strings.ContainsRune(path, 0) {
		return nil, nil, errors.New("browser CA bundle path must not contain a NUL byte")
	}
	info, err := os.Stat(path)
	if err != nil {
		return nil, nil, fmt.Errorf("inspect browser CA bundle: %w", err)
	}
	if !info.Mode().IsRegular() {
		return nil, nil, errors.New("browser CA bundle must be a regular file")
	}
	if info.Size() > maxTrustStoreBytes {
		return nil, nil, fmt.Errorf("browser CA bundle exceeds %d bytes", maxTrustStoreBytes)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, nil, fmt.Errorf("read browser CA bundle: %w", err)
	}
	if containsPrivateKey(data) {
		return nil, nil, errors.New("browser CA bundle contains private-key material")
	}
	certs, err := parseCertificatePEM(data, "browser CA bundle")
	if err != nil {
		return nil, nil, err
	}
	if len(certs) == 0 {
		return nil, nil, errors.New("browser CA bundle contains no certificates")
	}
	pool := x509.NewCertPool()
	for _, cert := range certs {
		pool.AddCert(cert)
	}
	return certs, pool, nil
}

func parseCertificatePEM(data []byte, label string) ([]*x509.Certificate, error) {
	var certs []*x509.Certificate
	rest := data
	for {
		var block *pem.Block
		block, rest = pem.Decode(rest)
		if block == nil {
			break
		}
		if block.Type != "CERTIFICATE" {
			return nil, fmt.Errorf("%s contains a non-certificate PEM block", label)
		}
		cert, err := x509.ParseCertificate(block.Bytes)
		if err != nil {
			return nil, fmt.Errorf("%s contains an invalid certificate: %w", label, err)
		}
		certs = append(certs, cert)
	}
	return certs, nil
}

func checkTrustState(
	stateDir string,
	storeCAs []*x509.Certificate,
	now time.Time,
) (map[string]bool, map[string]bool, error) {
	state, exists, err := loadState(filepath.Join(stateDir, stateFileName))
	if err != nil {
		return nil, nil, fmt.Errorf("verify trust state: %w", err)
	}
	if !exists {
		return nil, nil, errors.New("verify trust state: trust state is missing; run trust install first")
	}
	if state.Generation < 1 {
		return nil, nil, errors.New("verify trust state: trust state has no accepted bundle")
	}
	if state.ExpiresAt.IsZero() || !now.Before(state.ExpiresAt) {
		return nil, nil, errors.New("verify trust state: accepted trust bundle is expired")
	}
	activePEM, err := readTrustFile(
		filepath.Join(stateDir, activeCAFileName), maxTrustStoreBytes, "active CA file")
	if err != nil {
		return nil, nil, fmt.Errorf("verify trust state: %w", err)
	}
	if containsPrivateKey(activePEM) {
		return nil, nil, errors.New("verify trust state: active CA file contains private-key material")
	}
	activeCAs, err := parseCertificatePEM(activePEM, "active CA file")
	if err != nil {
		return nil, nil, fmt.Errorf("verify trust state: %w", err)
	}
	if len(activeCAs) == 0 {
		return nil, nil, errors.New("verify trust state: active CA set is empty")
	}
	revoked := make(map[string]bool, len(state.RevokedCaFingerprints))
	for _, fp := range state.RevokedCaFingerprints {
		revoked[fp] = true
	}
	storeFingerprints := make(map[string]bool, len(storeCAs))
	for _, cert := range storeCAs {
		storeFingerprints[fingerprint(cert.Raw)] = true
	}
	active := make(map[string]bool, len(activeCAs))
	for _, cert := range activeCAs {
		if !validActiveCA(cert, now) {
			return nil, nil, errors.New("verify trust state: active CA certificate is not a valid unexpired CA")
		}
		fp := fingerprint(cert.Raw)
		if revoked[fp] {
			return nil, nil, fmt.Errorf("verify trust state: active CA %s is revoked", fp)
		}
		active[fp] = true
		if !storeFingerprints[fp] {
			return nil, nil, fmt.Errorf("browser CA bundle is missing active directory CA %s", fp)
		}
	}
	for fp := range revoked {
		if storeFingerprints[fp] {
			return nil, nil, fmt.Errorf("browser CA bundle still trusts revoked CA %s", fp)
		}
	}
	return active, revoked, nil
}

func readTrustFile(path string, limit int64, label string) ([]byte, error) {
	info, err := os.Lstat(path)
	if err != nil {
		return nil, fmt.Errorf("inspect %s: %w", label, err)
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
		return nil, fmt.Errorf("%s must be a regular non-symlink file", label)
	}
	if info.Size() > limit {
		return nil, fmt.Errorf("%s exceeds %d bytes", label, limit)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, fmt.Errorf("read %s: %w", label, err)
	}
	return data, nil
}

func validActiveCA(cert *x509.Certificate, now time.Time) bool {
	if !cert.IsCA || !cert.BasicConstraintsValid ||
		cert.KeyUsage&x509.KeyUsageCertSign == 0 {
		return false
	}
	return !now.Before(cert.NotBefore) && now.Before(cert.NotAfter)
}

func dialVerifiedTLS(
	ctx context.Context,
	name, address string,
	roots *x509.CertPool,
) (*tls.Conn, error) {
	dialer := &tls.Dialer{
		NetDialer: &net.Dialer{Timeout: browserVerifyTimeout},
		Config: &tls.Config{
			MinVersion: tls.VersionTLS12,
			ServerName: name,
			RootCAs:    roots,
		},
	}
	conn, err := dialer.DialContext(ctx, "tcp", address)
	if err != nil {
		return nil, fmt.Errorf("verify TLS for %s at %s: %w", name, address, err)
	}
	tlsConn, ok := conn.(*tls.Conn)
	if !ok {
		_ = conn.Close()
		return nil, errors.New("TLS dialer returned a non-TLS connection")
	}
	return tlsConn, nil
}

func selectVerifiedChain(
	chains [][]*x509.Certificate,
	active, revoked map[string]bool,
) ([]*x509.Certificate, error) {
	if len(chains) == 0 {
		return nil, errors.New("server certificate did not verify")
	}
	for _, chain := range chains {
		if len(chain) == 0 {
			continue
		}
		root := chain[len(chain)-1]
		if active != nil && !active[fingerprint(root.Raw)] {
			continue
		}
		if chainUsesRevokedCA(chain, revoked) {
			continue
		}
		return chain, nil
	}
	if active != nil {
		return nil, errors.New("server certificate is not issued by an active directory CA")
	}
	return nil, errors.New("server certificate chain uses a revoked CA")
}

func chainUsesRevokedCA(chain []*x509.Certificate, revoked map[string]bool) bool {
	for _, cert := range chain {
		if revoked[fingerprint(cert.Raw)] {
			return true
		}
	}
	return false
}
