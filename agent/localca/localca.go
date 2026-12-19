// Package localca issues and stores a local certificate authority for .dir
// directory names. Private keys are written with mode 0600 and never appear
// in rendered text or in the public trust bundle.
package localca

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"errors"
	"fmt"
	"math/big"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

const (
	suffix              = ".dir"
	caCertFileName      = "ca-cert.pem"
	caKeyFileName       = "ca-key.pem"
	caIDPrefix          = "dir-local-ca-"
	caCommonName        = "phone-router local .dir CA"
	caOrganization      = "phone-router"
	caValidity          = 10 * 365 * 24 * time.Hour
	leafValidity        = 90 * 24 * time.Hour
	clockSkewAllowance  = 5 * time.Minute
	directoryMode       = 0o700
	certificateFileMode = 0o644
	privateKeyFileMode  = 0o600
)

// CA is one public certificate authority in the local CA store.
type CA struct {
	ID          string
	Fingerprint string
	PEM         string
}

type activeCA struct {
	id       string
	certPath string
	keyPath  string
	cert     *x509.Certificate
	certPEM  []byte
	key      *ecdsa.PrivateKey
}

// Authority is a loaded local certificate authority store. Its private keys
// are never rendered by formatting.
type Authority struct {
	dir          string
	active       []activeCA
	revoked      []string
	nextCaNumber int
}

// IssuedCertificate describes a signed leaf certificate and its stored files.
// It never contains private key material.
type IssuedCertificate struct {
	Name     string
	CertPath string
	KeyPath  string
}

// String redacts the authority private keys from formatted output.
func (a Authority) String() string {
	return "localca.Authority{dir=" + a.dir + "}"
}

// GoString redacts the authority private keys from %#v output.
func (a Authority) GoString() string {
	return a.String()
}

// ValidateDirectoryName checks that raw names a valid .dir directory name and
// returns the normalized lowercase form.
func ValidateDirectoryName(raw string) (string, error) {
	if raw == "" || strings.TrimSpace(raw) != raw {
		return "", errors.New("directory name must not be empty or contain surrounding whitespace")
	}
	name, err := config.NormalizeHostname(raw)
	if err != nil {
		return "", fmt.Errorf("directory name: %w", err)
	}
	if !strings.HasSuffix(name, suffix) {
		return "", fmt.Errorf("directory name %q must end with %s", raw, suffix)
	}
	if strings.TrimSuffix(name, suffix) == "" {
		return "", fmt.Errorf("directory name %q has no service label before %s", raw, suffix)
	}
	return name, nil
}

// LoadOrCreate loads the local CA store from dir, adopting a legacy single-CA
// store or creating a new CA when neither the CA certificate nor the CA
// private key exists.
func LoadOrCreate(dir string) (*Authority, error) {
	if err := validateAuthorityDir(dir); err != nil {
		return nil, err
	}
	stateExists, err := pathExists(filepath.Join(dir, stateFileName))
	if err != nil {
		return nil, fmt.Errorf("inspect CA state: %w", err)
	}
	if stateExists {
		return loadAuthority(dir)
	}
	return adoptOrCreateAuthority(dir)
}

func adoptOrCreateAuthority(dir string) (*Authority, error) {
	legacyCertPath := filepath.Join(dir, caCertFileName)
	legacyKeyPath := filepath.Join(dir, caKeyFileName)
	certExists, err := pathExists(legacyCertPath)
	if err != nil {
		return nil, fmt.Errorf("inspect CA certificate: %w", err)
	}
	keyExists, err := pathExists(legacyKeyPath)
	if err != nil {
		return nil, fmt.Errorf("inspect CA private key: %w", err)
	}
	switch {
	case certExists && keyExists:
		return adoptLegacyAuthority(dir, legacyCertPath, legacyKeyPath)
	case !certExists && !keyExists:
		return createAuthority(dir)
	case certExists:
		return nil, errors.New("local CA state is incomplete: CA private key file is missing")
	default:
		return nil, errors.New("local CA state is incomplete: CA certificate file is missing")
	}
}

func adoptLegacyAuthority(dir, certPath, keyPath string) (*Authority, error) {
	id := formatCAID(1)
	entry, err := loadActiveCA(id, certPath, keyPath)
	if err != nil {
		return nil, err
	}
	authority := &Authority{
		dir:          dir,
		active:       []activeCA{entry},
		revoked:      []string{},
		nextCaNumber: 2,
	}
	if err := authority.persist(); err != nil {
		return nil, err
	}
	return authority, nil
}

func createAuthority(dir string) (*Authority, error) {
	if err := os.MkdirAll(dir, directoryMode); err != nil {
		return nil, fmt.Errorf("create local CA directory: %w", err)
	}
	certPath := filepath.Join(dir, caCertFileName)
	keyPath := filepath.Join(dir, caKeyFileName)
	entry, err := writeNewCA(formatCAID(1), certPath, keyPath)
	if err != nil {
		return nil, err
	}
	authority := &Authority{
		dir:          dir,
		active:       []activeCA{entry},
		revoked:      []string{},
		nextCaNumber: 2,
	}
	if err := authority.persist(); err != nil {
		removeCAFiles(keyPath, certPath)
		return nil, err
	}
	return authority, nil
}

// ActiveCAs returns the active public CAs in creation order. The last entry
// is the current issuer for new leaves.
func (a *Authority) ActiveCAs() []CA {
	if a == nil {
		return nil
	}
	cas := make([]CA, 0, len(a.active))
	for _, entry := range a.active {
		cas = append(cas, CA{
			ID:          entry.id,
			Fingerprint: fingerprint(entry.cert.Raw),
			PEM:         string(entry.certPEM),
		})
	}
	return cas
}

// RevokedFingerprints returns the permanent revoked CA fingerprint deny list.
func (a *Authority) RevokedFingerprints() []string {
	if a == nil {
		return nil
	}
	return append([]string{}, a.revoked...)
}

// TrustBundlePEM returns all active public CA certificates in PEM form. It
// never contains private key material.
func (a *Authority) TrustBundlePEM() []byte {
	if a == nil {
		return nil
	}
	var bundle []byte
	for _, entry := range a.active {
		bundle = append(bundle, entry.certPEM...)
		if !bytes.HasSuffix(bundle, []byte("\n")) {
			bundle = append(bundle, '\n')
		}
	}
	return bundle
}

// Rotate creates a new CA with a new id and appends it to the active set. The
// previous CA stays active during the overlap so existing leaves keep
// verifying; new leaves are issued under the new CA.
func (a *Authority) Rotate() (CA, error) {
	if a == nil {
		return CA{}, errors.New("local CA authority is not initialized")
	}
	if len(a.active) >= maxActiveCAs {
		return CA{}, fmt.Errorf("local CA store already has %d active CAs", maxActiveCAs)
	}
	id := formatCAID(a.nextCaNumber)
	certPath := filepath.Join(a.dir, caCertificateFileName(id))
	keyPath := filepath.Join(a.dir, caPrivateKeyFileName(id))
	entry, err := writeNewCA(id, certPath, keyPath)
	if err != nil {
		return CA{}, err
	}
	prospective := append(append([]activeCA{}, a.active...), entry)
	if err := saveCAState(a.dir, prospective, a.revoked, a.nextCaNumber+1); err != nil {
		removeCAFiles(keyPath, certPath)
		return CA{}, err
	}
	a.active = prospective
	a.nextCaNumber++
	return CA{
		ID:          id,
		Fingerprint: fingerprint(entry.cert.Raw),
		PEM:         string(entry.certPEM),
	}, nil
}

// Revoke removes the active CA with id from the trust set, adds its
// fingerprint to the permanent deny list and destroys its private key.
func (a *Authority) Revoke(id string) (CA, error) {
	if a == nil {
		return CA{}, errors.New("local CA authority is not initialized")
	}
	index := activeCAIndex(a.active, id)
	if index < 0 {
		return CA{}, fmt.Errorf("local CA %q is not active", id)
	}
	target := a.active[index]
	public := CA{
		ID:          target.id,
		Fingerprint: fingerprint(target.cert.Raw),
		PEM:         string(target.certPEM),
	}
	remaining := make([]activeCA, 0, len(a.active)-1)
	remaining = append(remaining, a.active[:index]...)
	remaining = append(remaining, a.active[index+1:]...)
	revoked, err := appendRevoked(a.revoked, public.Fingerprint)
	if err != nil {
		return CA{}, err
	}
	if err := saveCAState(a.dir, remaining, revoked, a.nextCaNumber); err != nil {
		return CA{}, err
	}
	a.active = remaining
	a.revoked = revoked
	if err := os.Remove(target.keyPath); err != nil && !errors.Is(err, os.ErrNotExist) {
		return CA{}, fmt.Errorf("destroy CA private key: %w", err)
	}
	if err := os.Remove(target.certPath); err != nil && !errors.Is(err, os.ErrNotExist) {
		return CA{}, fmt.Errorf("remove CA certificate: %w", err)
	}
	return public, nil
}

// Issue creates a leaf certificate for name signed by the newest active CA.
// The leaf private key is stored with mode 0600 and is never returned.
func (a *Authority) Issue(name string) (IssuedCertificate, error) {
	if a == nil {
		return IssuedCertificate{}, errors.New("local CA authority is not initialized")
	}
	if len(a.active) == 0 {
		return IssuedCertificate{}, errors.New("local CA authority has no active CA")
	}
	normalized, err := ValidateDirectoryName(name)
	if err != nil {
		return IssuedCertificate{}, err
	}
	issuer := a.active[len(a.active)-1]
	key, err := generatePrivateKey()
	if err != nil {
		return IssuedCertificate{}, err
	}
	certPEM, err := createLeafCertificate(issuer.cert, issuer.key, &key.PublicKey, normalized, time.Now())
	if err != nil {
		return IssuedCertificate{}, err
	}
	keyPEM, err := encodePrivateKey(key)
	if err != nil {
		return IssuedCertificate{}, err
	}
	certPath := filepath.Join(a.dir, normalized+".cert.pem")
	keyPath := filepath.Join(a.dir, normalized+".key.pem")
	if err := writeFileAtomic(keyPath, keyPEM, privateKeyFileMode); err != nil {
		return IssuedCertificate{}, fmt.Errorf("write %s private key: %w", normalized, err)
	}
	if err := writeFileAtomic(certPath, certPEM, certificateFileMode); err != nil {
		return IssuedCertificate{}, fmt.Errorf("write %s certificate: %w", normalized, err)
	}
	return IssuedCertificate{Name: normalized, CertPath: certPath, KeyPath: keyPath}, nil
}

func writeNewCA(id, certPath, keyPath string) (activeCA, error) {
	key, err := generatePrivateKey()
	if err != nil {
		return activeCA{}, err
	}
	certPEM, err := createCACertificate(key, time.Now())
	if err != nil {
		return activeCA{}, err
	}
	keyPEM, err := encodePrivateKey(key)
	if err != nil {
		return activeCA{}, err
	}
	if err := writeFileAtomic(keyPath, keyPEM, privateKeyFileMode); err != nil {
		return activeCA{}, fmt.Errorf("write CA private key: %w", err)
	}
	if err := writeFileAtomic(certPath, certPEM, certificateFileMode); err != nil {
		return activeCA{}, fmt.Errorf("write CA certificate: %w", err)
	}
	return loadActiveCA(id, certPath, keyPath)
}

func loadActiveCA(id, certPath, keyPath string) (activeCA, error) {
	key, err := readPrivateKey(keyPath)
	if err != nil {
		return activeCA{}, fmt.Errorf("load CA private key: %w", err)
	}
	certPEM, cert, err := readCertificate(certPath)
	if err != nil {
		return activeCA{}, fmt.Errorf("load CA certificate: %w", err)
	}
	if !cert.IsCA || !cert.BasicConstraintsValid {
		return activeCA{}, errors.New("CA certificate is not a valid certificate authority")
	}
	if cert.KeyUsage&x509.KeyUsageCertSign == 0 {
		return activeCA{}, errors.New("CA certificate does not permit certificate signing")
	}
	publicKey, ok := cert.PublicKey.(*ecdsa.PublicKey)
	if !ok || !key.PublicKey.Equal(publicKey) {
		return activeCA{}, errors.New("CA private key does not match CA certificate")
	}
	now := time.Now()
	if now.Before(cert.NotBefore.Add(-clockSkewAllowance)) || now.After(cert.NotAfter.Add(clockSkewAllowance)) {
		return activeCA{}, errors.New("CA certificate is not valid at the current time")
	}
	return activeCA{
		id:       id,
		certPath: certPath,
		keyPath:  keyPath,
		cert:     cert,
		certPEM:  certPEM,
		key:      key,
	}, nil
}

func (a *Authority) persist() error {
	return saveCAState(a.dir, a.active, a.revoked, a.nextCaNumber)
}

func validateAuthorityDir(dir string) error {
	if strings.TrimSpace(dir) == "" {
		return errors.New("local CA directory is required")
	}
	if strings.ContainsRune(dir, 0) {
		return errors.New("local CA directory must not contain a NUL byte")
	}
	return nil
}

func activeCAIndex(active []activeCA, id string) int {
	for index, entry := range active {
		if entry.id == id {
			return index
		}
	}
	return -1
}

func formatCAID(number int) string {
	return fmt.Sprintf("%s%d", caIDPrefix, number)
}

func caCertificateFileName(id string) string {
	return "ca-" + id + "-cert.pem"
}

func caPrivateKeyFileName(id string) string {
	return "ca-" + id + "-key.pem"
}

func removeCAFiles(keyPath, certPath string) {
	_ = os.Remove(keyPath)
	_ = os.Remove(certPath)
}

func readPrivateKey(path string) (*ecdsa.PrivateKey, error) {
	info, err := os.Lstat(path)
	if err != nil {
		return nil, err
	}
	if info.Mode()&os.ModeSymlink != 0 {
		return nil, errors.New("private key file must not be a symlink")
	}
	if !info.Mode().IsRegular() {
		return nil, errors.New("private key file must be a regular file")
	}
	if permissions := info.Mode().Perm(); permissions&0o077 != 0 {
		return nil, fmt.Errorf("private key file has mode %04o; restrict it to 0600", permissions)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	block, _ := pem.Decode(data)
	if block == nil || block.Type != "EC PRIVATE KEY" {
		return nil, errors.New("private key file does not contain an EC private key")
	}
	key, err := x509.ParseECPrivateKey(block.Bytes)
	if err != nil {
		return nil, fmt.Errorf("parse EC private key: %w", err)
	}
	return key, nil
}

func readCertificate(path string) ([]byte, *x509.Certificate, error) {
	info, err := os.Lstat(path)
	if err != nil {
		return nil, nil, err
	}
	if !info.Mode().IsRegular() {
		return nil, nil, errors.New("certificate file must be a regular file")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, nil, err
	}
	block, _ := pem.Decode(data)
	if block == nil || block.Type != "CERTIFICATE" {
		return nil, nil, errors.New("certificate file does not contain a certificate")
	}
	cert, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		return nil, nil, fmt.Errorf("parse certificate: %w", err)
	}
	return data, cert, nil
}

func createCACertificate(key *ecdsa.PrivateKey, now time.Time) ([]byte, error) {
	serial, err := randomSerial()
	if err != nil {
		return nil, err
	}
	now = now.UTC()
	template := &x509.Certificate{
		SerialNumber: serial,
		Subject: pkix.Name{
			CommonName:   caCommonName,
			Organization: []string{caOrganization},
		},
		NotBefore:             now.Add(-clockSkewAllowance),
		NotAfter:              now.Add(caValidity),
		KeyUsage:              x509.KeyUsageCertSign | x509.KeyUsageCRLSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
		MaxPathLen:            0,
		MaxPathLenZero:        true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		return nil, fmt.Errorf("create CA certificate: %w", err)
	}
	return pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), nil
}

func createLeafCertificate(
	caCert *x509.Certificate,
	caKey *ecdsa.PrivateKey,
	leafPublic *ecdsa.PublicKey,
	name string,
	now time.Time) ([]byte, error) {
	serial, err := randomSerial()
	if err != nil {
		return nil, err
	}
	now = now.UTC()
	notAfter := now.Add(leafValidity)
	if notAfter.After(caCert.NotAfter) {
		notAfter = caCert.NotAfter
	}
	if !notAfter.After(now) {
		return nil, errors.New("CA certificate is expired")
	}
	template := &x509.Certificate{
		SerialNumber:          serial,
		Subject:               pkix.Name{CommonName: name},
		DNSNames:              []string{name},
		NotBefore:             now.Add(-clockSkewAllowance),
		NotAfter:              notAfter,
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, caCert, leafPublic, caKey)
	if err != nil {
		return nil, fmt.Errorf("create %s certificate: %w", name, err)
	}
	return pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), nil
}

func generatePrivateKey() (*ecdsa.PrivateKey, error) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, fmt.Errorf("generate EC private key: %w", err)
	}
	return key, nil
}

func encodePrivateKey(key *ecdsa.PrivateKey) ([]byte, error) {
	der, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		return nil, fmt.Errorf("marshal EC private key: %w", err)
	}
	return pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: der}), nil
}

func randomSerial() (*big.Int, error) {
	limit := new(big.Int).Lsh(big.NewInt(1), 128)
	serial, err := rand.Int(rand.Reader, limit)
	if err != nil {
		return nil, fmt.Errorf("generate certificate serial number: %w", err)
	}
	if serial.Sign() == 0 {
		serial = big.NewInt(1)
	}
	return serial, nil
}

func pathExists(path string) (bool, error) {
	_, err := os.Lstat(path)
	if err == nil {
		return true, nil
	}
	if errors.Is(err, os.ErrNotExist) {
		return false, nil
	}
	return false, err
}

func writeFileAtomic(path string, data []byte, mode os.FileMode) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, directoryMode); err != nil {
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
			os.Remove(tempPath)
		}
	}()
	if err := temp.Chmod(mode); err != nil {
		temp.Close()
		return err
	}
	if _, err := temp.Write(data); err != nil {
		temp.Close()
		return err
	}
	if err := temp.Sync(); err != nil {
		temp.Close()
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
