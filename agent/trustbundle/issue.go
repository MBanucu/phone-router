package trustbundle

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// SigningKey is an ES256 trust bundle signing key stored on the issuing
// device. Its private key is never rendered by formatting.
type SigningKey struct {
	key  *ecdsa.PrivateKey
	spki []byte
	path string
}

type publishedState struct {
	generation int64
	revoked    []string
}

type issuedCA struct {
	ID             string `json:"id"`
	Fingerprint    string `json:"fingerprint"`
	CertificatePEM string `json:"certificatePem"`
}

type issuedSigner struct {
	Algorithm     string `json:"algorithm"`
	PublicKeySpki string `json:"publicKeySpki"`
}

type issuedPayload struct {
	Generation            int64      `json:"generation"`
	SignerKeyID           string     `json:"signerKeyId"`
	IssuedAt              string     `json:"issuedAt"`
	NotBefore             string     `json:"notBefore"`
	ExpiresAt             string     `json:"expiresAt"`
	CAs                   []issuedCA `json:"cas"`
	RevokedCaFingerprints []string   `json:"revokedCaFingerprints"`
}

type issuedEnvelope struct {
	Schema    string       `json:"schema"`
	Signer    issuedSigner `json:"signer"`
	Payload   string       `json:"payload"`
	Signature string       `json:"signature"`
}

// Publisher builds, signs and atomically writes a trust bundle whose active
// CAs overlap during rotation and whose revoked CA deny list never shrinks.
type Publisher struct {
	SigningKeyFile string
	BundleFile     string
	Lifetime       time.Duration
	Now            func() time.Time
}

// Publication describes one signed bundle written by a Publisher.
type Publication struct {
	Generation  int64
	SignerKeyID string
	ExpiresAt   time.Time
	ActiveCAs   int
	RevokedCAs  int
	BundleFile  string
}

// String redacts the signing private key from formatted output.
func (k SigningKey) String() string {
	return "trustbundle.SigningKey{path=" + k.path + "}"
}

// GoString redacts the signing private key from %#v output.
func (k SigningKey) GoString() string {
	return k.String()
}

// Pin returns the bootstrap pin: sha256 of the DER SubjectPublicKeyInfo.
func (k *SigningKey) Pin() string {
	if k == nil {
		return ""
	}
	return fingerprint(k.spki)
}

// LoadOrCreateSigningKey loads an ES256 signing key with mode 0600, or
// creates a new P-256 key when the file does not exist.
func LoadOrCreateSigningKey(path string) (*SigningKey, error) {
	if strings.TrimSpace(path) == "" {
		return nil, errors.New("signing key file is required")
	}
	if strings.ContainsRune(path, 0) {
		return nil, errors.New("signing key file must not contain a NUL byte")
	}
	info, err := os.Lstat(path)
	if errors.Is(err, os.ErrNotExist) {
		return createSigningKey(path)
	}
	if err != nil {
		return nil, fmt.Errorf("inspect signing key: %w", err)
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
		return nil, errors.New("signing key file must be a regular non-symlink file")
	}
	if permissions := info.Mode().Perm(); permissions&0o077 != 0 {
		return nil, fmt.Errorf("signing key file has mode %04o; restrict it to 0600", permissions)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, fmt.Errorf("read signing key: %w", err)
	}
	block, _ := pem.Decode(data)
	if block == nil || block.Type != "EC PRIVATE KEY" {
		return nil, errors.New("signing key file does not contain an EC private key")
	}
	key, err := x509.ParseECPrivateKey(block.Bytes)
	if err != nil {
		return nil, fmt.Errorf("parse signing key: %w", err)
	}
	if key.Curve != elliptic.P256() {
		return nil, errors.New("signing key must use ECDSA P-256")
	}
	return newSigningKey(key, path)
}

func createSigningKey(path string) (*SigningKey, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return nil, fmt.Errorf("create signing key directory: %w", err)
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, fmt.Errorf("generate signing key: %w", err)
	}
	der, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		return nil, fmt.Errorf("marshal signing key: %w", err)
	}
	data := pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: der})
	if err := writeFileAtomic(path, data, 0o600); err != nil {
		return nil, fmt.Errorf("write signing key: %w", err)
	}
	return newSigningKey(key, path)
}

func newSigningKey(key *ecdsa.PrivateKey, path string) (*SigningKey, error) {
	spki, err := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if err != nil {
		return nil, fmt.Errorf("marshal signing public key: %w", err)
	}
	return &SigningKey{key: key, spki: spki, path: path}, nil
}

// Publish signs activeCAs and revoked with a strictly higher generation than
// the previous bundle in BundleFile, then writes the envelope atomically. A
// revoked CA fingerprint stays denied forever even if a later call omits it.
func (p Publisher) Publish(activeCAs []CA, revoked []string) (Publication, error) {
	if err := validatePublisher(p); err != nil {
		return Publication{}, err
	}
	now := p.now()
	lifetime := p.Lifetime
	if lifetime == 0 {
		lifetime = maxBundleLifetime
	}
	if lifetime <= 0 || lifetime > maxBundleLifetime {
		return Publication{}, fmt.Errorf("trust bundle lifetime must be positive and at most %s", maxBundleLifetime)
	}
	if len(activeCAs) > maxCertificates {
		return Publication{}, fmt.Errorf("trust bundle has more than %d active CAs", maxCertificates)
	}
	previous, exists, err := readPublishedState(p.BundleFile)
	if err != nil {
		return Publication{}, err
	}
	denied, err := mergeRevoked(previous.revoked, revoked)
	if err != nil {
		return Publication{}, err
	}
	if len(denied) > maxRevokedFingerprints {
		return Publication{}, fmt.Errorf("trust bundle has more than %d revoked CA fingerprints", maxRevokedFingerprints)
	}
	if err := validateCAs(activeCAs, denied, now); err != nil {
		return Publication{}, err
	}
	generation := int64(1)
	if exists {
		generation = previous.generation + 1
	}
	signer, err := LoadOrCreateSigningKey(p.SigningKeyFile)
	if err != nil {
		return Publication{}, err
	}
	envelope, bundle, err := signBundle(signer, generation, activeCAs, denied, now, lifetime)
	if err != nil {
		return Publication{}, err
	}
	if len(envelope) > MaxEnvelopeBytes {
		return Publication{}, fmt.Errorf("trust bundle exceeds %d bytes", MaxEnvelopeBytes)
	}
	if err := writeFileAtomic(p.BundleFile, envelope, 0o644); err != nil {
		return Publication{}, fmt.Errorf("write trust bundle: %w", err)
	}
	return Publication{
		Generation:  generation,
		SignerKeyID: bundle.SignerKeyID,
		ExpiresAt:   bundle.ExpiresAt,
		ActiveCAs:   len(activeCAs),
		RevokedCAs:  len(denied),
		BundleFile:  p.BundleFile,
	}, nil
}

func signBundle(
	signer *SigningKey,
	generation int64,
	activeCAs []CA,
	revoked []string,
	now time.Time,
	lifetime time.Duration) ([]byte, Bundle, error) {
	issuedAt := now.UTC().Truncate(time.Second)
	notBefore := issuedAt
	expiresAt := notBefore.Add(lifetime)
	payloadCAs := make([]issuedCA, 0, len(activeCAs))
	for _, ca := range activeCAs {
		certificate, err := parsePublicCA(ca.PEM)
		if err != nil {
			return nil, Bundle{}, fmt.Errorf("trust bundle CA %q: %w", ca.ID, err)
		}
		payloadCAs = append(payloadCAs, issuedCA{
			ID:             ca.ID,
			Fingerprint:    ca.Fingerprint,
			CertificatePEM: string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: certificate.Raw})),
		})
	}
	revokedList := revoked
	if revokedList == nil {
		revokedList = []string{}
	}
	payloadDocument := issuedPayload{
		Generation:            generation,
		SignerKeyID:           signer.Pin(),
		IssuedAt:              issuedAt.Format(timestampLayout),
		NotBefore:             notBefore.Format(timestampLayout),
		ExpiresAt:             expiresAt.Format(timestampLayout),
		CAs:                   payloadCAs,
		RevokedCaFingerprints: revokedList,
	}
	payloadBytes, err := json.Marshal(payloadDocument)
	if err != nil {
		return nil, Bundle{}, fmt.Errorf("marshal trust bundle payload: %w", err)
	}
	digest := sha256.Sum256(append([]byte(Schema+"\n"), payloadBytes...))
	signature, err := ecdsa.SignASN1(rand.Reader, signer.key, digest[:])
	if err != nil {
		return nil, Bundle{}, fmt.Errorf("sign trust bundle: %w", err)
	}
	envelopeDocument := issuedEnvelope{
		Schema: Schema,
		Signer: issuedSigner{
			Algorithm:     "ES256",
			PublicKeySpki: base64.RawURLEncoding.EncodeToString(signer.spki),
		},
		Payload:   base64.RawURLEncoding.EncodeToString(payloadBytes),
		Signature: base64.RawURLEncoding.EncodeToString(signature),
	}
	envelopeBytes, err := json.Marshal(envelopeDocument)
	if err != nil {
		return nil, Bundle{}, fmt.Errorf("marshal trust bundle envelope: %w", err)
	}
	verified, err := Verify(envelopeBytes, []string{signer.Pin()}, issuedAt)
	if err != nil {
		return nil, Bundle{}, fmt.Errorf("verify signed trust bundle: %w", err)
	}
	return envelopeBytes, verified, nil
}

func readPublishedState(path string) (publishedState, bool, error) {
	info, err := os.Lstat(path)
	if errors.Is(err, os.ErrNotExist) {
		return publishedState{}, false, nil
	}
	if err != nil {
		return publishedState{}, false, fmt.Errorf("inspect previous trust bundle: %w", err)
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.Mode().IsRegular() {
		return publishedState{}, false, errors.New("previous trust bundle must be a regular non-symlink file")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return publishedState{}, false, fmt.Errorf("read previous trust bundle: %w", err)
	}
	state, err := decodePublishedState(data)
	if err != nil {
		return publishedState{}, false, fmt.Errorf("previous trust bundle: %w", err)
	}
	return state, true, nil
}

func decodePublishedState(data []byte) (publishedState, error) {
	if len(data) == 0 {
		return publishedState{}, errors.New("file is empty")
	}
	if len(data) > MaxEnvelopeBytes {
		return publishedState{}, fmt.Errorf("bundle exceeds %d bytes", MaxEnvelopeBytes)
	}
	envelope, err := parseEnvelope(data)
	if err != nil {
		return publishedState{}, err
	}
	fields, err := decodeExactFields(envelope.Payload, payloadFieldNames)
	if err != nil {
		return publishedState{}, fmt.Errorf("payload: %w", err)
	}
	var generation int64
	if err := decodeField(fields, "generation", &generation); err != nil {
		return publishedState{}, err
	}
	if generation < 1 {
		return publishedState{}, errors.New("generation must be positive")
	}
	revoked, err := decodeRevoked(mustField(fields, "revokedCaFingerprints"))
	if err != nil {
		return publishedState{}, err
	}
	return publishedState{generation: generation, revoked: revoked}, nil
}

func (p Publisher) now() time.Time {
	if p.Now != nil {
		return p.Now().UTC().Truncate(time.Second)
	}
	return time.Now().UTC().Truncate(time.Second)
}

func validatePublisher(p Publisher) error {
	if strings.TrimSpace(p.SigningKeyFile) == "" {
		return errors.New("signing key file is required")
	}
	if strings.TrimSpace(p.BundleFile) == "" {
		return errors.New("trust bundle output file is required")
	}
	if strings.ContainsRune(p.SigningKeyFile, 0) || strings.ContainsRune(p.BundleFile, 0) {
		return errors.New("trust bundle paths must not contain a NUL byte")
	}
	return nil
}
