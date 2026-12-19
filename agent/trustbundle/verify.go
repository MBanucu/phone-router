// Package trustbundle verifies and installs the directory's signed public
// trust bundle for .dir local-CA certificates. It rejects private-key
// material, rollback, pin mismatches and revoked CA resurrection, and writes
// only public CA certificates and non-secret state.
package trustbundle

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"regexp"
	"strings"
	"time"
)

const (
	// Schema is the trust bundle envelope and signature domain schema.
	Schema = "phone-router.trust-bundle.v1"
	// MaxEnvelopeBytes bounds the signed bundle envelope size.
	MaxEnvelopeBytes = 64 << 10

	maxCertificates        = 8
	maxRevokedFingerprints = 64
	maxCAIDLength          = 128
	maxBundleLifetime      = 24 * time.Hour
	timestampLayout        = "2006-01-02T15:04:05Z"
	privateKeyMarker       = "PRIVATE KEY"
)

var (
	pinPattern        = regexp.MustCompile(`^sha256:[0-9a-f]{64}$`)
	timestampPattern  = regexp.MustCompile(`^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$`)
	payloadFieldNames = []string{
		"generation",
		"signerKeyId",
		"issuedAt",
		"notBefore",
		"expiresAt",
		"cas",
		"revokedCaFingerprints",
	}
	caFieldNames       = []string{"id", "fingerprint", "certificatePem"}
	envelopeFieldNames = []string{"schema", "signer", "payload", "signature"}
	signerFieldNames   = []string{"algorithm", "publicKeySpki"}
)

// Bundle is a verified signed trust bundle.
type Bundle struct {
	Generation            int64
	SignerKeyID           string
	IssuedAt              time.Time
	NotBefore             time.Time
	ExpiresAt             time.Time
	CAs                   []CA
	RevokedCaFingerprints []string
	digest                string
}

// CA is one active public certificate authority from a verified bundle.
type CA struct {
	ID          string
	Fingerprint string
	PEM         string
}

type signedEnvelope struct {
	Schema    string
	Algorithm string
	SPKI      []byte
	Payload   []byte
	Signature []byte
}

type payload struct {
	Generation            int64
	SignerKeyID           string
	IssuedAt              time.Time
	NotBefore             time.Time
	ExpiresAt             time.Time
	CAs                   []CA
	RevokedCaFingerprints []string
}

// ValidatePin checks one bootstrap pin in sha256:<64 lowercase hex> form.
func ValidatePin(pin string) error {
	if !pinPattern.MatchString(pin) {
		return fmt.Errorf("bootstrap pin %q must be sha256:<64 lowercase hex>", pin)
	}
	return nil
}

// ValidatePins checks that at least one valid bootstrap pin is configured.
func ValidatePins(pins []string) error {
	if len(pins) == 0 {
		return errors.New("at least one trust.bootstrapPins entry is required")
	}
	for _, pin := range pins {
		if err := ValidatePin(pin); err != nil {
			return err
		}
	}
	return nil
}

// Verify checks the signed envelope against the configured pins and validity
// window, and rejects private-key material, invalid CAs and revoked active CAs.
func Verify(envelopeBytes []byte, pins []string, now time.Time) (Bundle, error) {
	if err := ValidatePins(pins); err != nil {
		return Bundle{}, err
	}
	if len(envelopeBytes) == 0 {
		return Bundle{}, errors.New("trust bundle is empty")
	}
	if len(envelopeBytes) > MaxEnvelopeBytes {
		return Bundle{}, fmt.Errorf("trust bundle exceeds %d bytes", MaxEnvelopeBytes)
	}
	if containsPrivateKey(envelopeBytes) {
		return Bundle{}, errors.New("trust bundle contains private-key material")
	}
	envelope, err := parseEnvelope(envelopeBytes)
	if err != nil {
		return Bundle{}, err
	}
	signerFingerprint := fingerprint(envelope.SPKI)
	if !pinMatches(pins, signerFingerprint) {
		return Bundle{}, errors.New("trust bundle signer does not match a configured bootstrap pin")
	}
	if containsPrivateKey(envelope.Payload) {
		return Bundle{}, errors.New("trust bundle payload contains private-key material")
	}
	verified, err := parsePayload(envelope.Payload, signerFingerprint, now)
	if err != nil {
		return Bundle{}, err
	}
	if err := verifySignature(envelope); err != nil {
		return Bundle{}, err
	}
	verified.digest = fingerprint(envelopeBytes)
	return verified, nil
}

func parseEnvelope(data []byte) (signedEnvelope, error) {
	fields, err := decodeExactFields(data, envelopeFieldNames)
	if err != nil {
		return signedEnvelope{}, fmt.Errorf("trust bundle envelope: %w", err)
	}
	var schema string
	if err := decodeField(fields, "schema", &schema); err != nil {
		return signedEnvelope{}, err
	}
	if schema != Schema {
		return signedEnvelope{}, fmt.Errorf("trust bundle schema must be %q", Schema)
	}
	signerFields, err := decodeExactFields(mustField(fields, "signer"), signerFieldNames)
	if err != nil {
		return signedEnvelope{}, fmt.Errorf("trust bundle signer: %w", err)
	}
	var algorithm, spkiValue string
	if err := decodeField(signerFields, "algorithm", &algorithm); err != nil {
		return signedEnvelope{}, err
	}
	if err := decodeField(signerFields, "publicKeySpki", &spkiValue); err != nil {
		return signedEnvelope{}, err
	}
	if algorithm != "ES256" {
		return signedEnvelope{}, errors.New("trust bundle signer algorithm must be ES256")
	}
	spki, err := decodeBase64URL(spkiValue)
	if err != nil {
		return signedEnvelope{}, fmt.Errorf("trust bundle signer publicKeySpki: %w", err)
	}
	parsedKey, err := x509.ParsePKIXPublicKey(spki)
	if err != nil {
		return signedEnvelope{}, fmt.Errorf("trust bundle signer public key: %w", err)
	}
	key, ok := parsedKey.(*ecdsa.PublicKey)
	if !ok || key.Curve != elliptic.P256() {
		return signedEnvelope{}, errors.New("trust bundle signer public key must be ECDSA P-256")
	}
	var payloadValue, signatureValue string
	if err := decodeField(fields, "payload", &payloadValue); err != nil {
		return signedEnvelope{}, err
	}
	if err := decodeField(fields, "signature", &signatureValue); err != nil {
		return signedEnvelope{}, err
	}
	payloadBytes, err := decodeBase64URL(payloadValue)
	if err != nil {
		return signedEnvelope{}, fmt.Errorf("trust bundle payload: %w", err)
	}
	signature, err := decodeBase64URL(signatureValue)
	if err != nil {
		return signedEnvelope{}, fmt.Errorf("trust bundle signature: %w", err)
	}
	return signedEnvelope{
		Schema:    schema,
		Algorithm: algorithm,
		SPKI:      spki,
		Payload:   payloadBytes,
		Signature: signature,
	}, nil
}

func parsePayload(data []byte, signerFingerprint string, now time.Time) (Bundle, error) {
	fields, err := decodeExactFields(data, payloadFieldNames)
	if err != nil {
		return Bundle{}, fmt.Errorf("trust bundle payload: %w", err)
	}
	var generation int64
	if err := decodeField(fields, "generation", &generation); err != nil {
		return Bundle{}, err
	}
	if generation < 1 {
		return Bundle{}, errors.New("trust bundle generation must be positive")
	}
	var signerKeyID string
	if err := decodeField(fields, "signerKeyId", &signerKeyID); err != nil {
		return Bundle{}, err
	}
	if err := ValidatePin(signerKeyID); err != nil {
		return Bundle{}, fmt.Errorf("trust bundle signerKeyId: %w", err)
	}
	if !sameFingerprint(signerKeyID, signerFingerprint) {
		return Bundle{}, errors.New("trust bundle signerKeyId does not match the signer public key")
	}
	issuedAt, err := decodeTimestamp(fields, "issuedAt")
	if err != nil {
		return Bundle{}, err
	}
	notBefore, err := decodeTimestamp(fields, "notBefore")
	if err != nil {
		return Bundle{}, err
	}
	expiresAt, err := decodeTimestamp(fields, "expiresAt")
	if err != nil {
		return Bundle{}, err
	}
	if issuedAt.After(notBefore) || !notBefore.Before(expiresAt) {
		return Bundle{}, errors.New("trust bundle validity window is invalid")
	}
	if expiresAt.Sub(notBefore) > maxBundleLifetime {
		return Bundle{}, errors.New("trust bundle lifetime exceeds 24 hours")
	}
	if now.Before(notBefore) || !now.Before(expiresAt) {
		return Bundle{}, errors.New("trust bundle is outside its validity window")
	}
	cas, err := decodeCAs(mustField(fields, "cas"))
	if err != nil {
		return Bundle{}, err
	}
	revoked, err := decodeRevoked(mustField(fields, "revokedCaFingerprints"))
	if err != nil {
		return Bundle{}, err
	}
	if err := validateCAs(cas, revoked, now); err != nil {
		return Bundle{}, err
	}
	return Bundle{
		Generation:            generation,
		SignerKeyID:           signerKeyID,
		IssuedAt:              issuedAt,
		NotBefore:             notBefore,
		ExpiresAt:             expiresAt,
		CAs:                   cas,
		RevokedCaFingerprints: revoked,
	}, nil
}

func decodeCAs(raw json.RawMessage) ([]CA, error) {
	if isNull(raw) {
		return nil, errors.New("trust bundle cas must be an array")
	}
	var entries []json.RawMessage
	if err := json.Unmarshal(raw, &entries); err != nil {
		return nil, fmt.Errorf("trust bundle cas: %w", err)
	}
	if len(entries) > maxCertificates {
		return nil, fmt.Errorf("trust bundle has more than %d CAs", maxCertificates)
	}
	cas := make([]CA, 0, len(entries))
	for index, entry := range entries {
		fields, err := decodeExactFields(entry, caFieldNames)
		if err != nil {
			return nil, fmt.Errorf("trust bundle cas[%d]: %w", index, err)
		}
		var id, fp, certificatePEM string
		if err := decodeField(fields, "id", &id); err != nil {
			return nil, err
		}
		if !isPrintableID(id) {
			return nil, fmt.Errorf("trust bundle cas[%d].id is invalid", index)
		}
		if err := decodeField(fields, "fingerprint", &fp); err != nil {
			return nil, err
		}
		if err := ValidatePin(fp); err != nil {
			return nil, fmt.Errorf("trust bundle cas[%d].fingerprint: %w", index, err)
		}
		if err := decodeField(fields, "certificatePem", &certificatePEM); err != nil {
			return nil, err
		}
		certificate, err := parsePublicCA(certificatePEM)
		if err != nil {
			return nil, fmt.Errorf("trust bundle cas[%d]: %w", index, err)
		}
		cas = append(cas, CA{
			ID:          id,
			Fingerprint: fp,
			PEM:         string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: certificate.Raw})),
		})
	}
	return cas, nil
}

func decodeRevoked(raw json.RawMessage) ([]string, error) {
	if isNull(raw) {
		return nil, errors.New("trust bundle revokedCaFingerprints must be an array")
	}
	var revoked []string
	if err := json.Unmarshal(raw, &revoked); err != nil {
		return nil, fmt.Errorf("trust bundle revokedCaFingerprints: %w", err)
	}
	if len(revoked) > maxRevokedFingerprints {
		return nil, fmt.Errorf("trust bundle has more than %d revoked CA fingerprints", maxRevokedFingerprints)
	}
	for index, fp := range revoked {
		if err := ValidatePin(fp); err != nil {
			return nil, fmt.Errorf("trust bundle revokedCaFingerprints[%d]: %w", index, err)
		}
	}
	return revoked, nil
}

func validateCAs(cas []CA, revoked []string, now time.Time) error {
	revokedSet := make(map[string]bool, len(revoked))
	for _, fp := range revoked {
		revokedSet[fp] = true
	}
	seenIDs := make(map[string]bool, len(cas))
	seenFingerprints := make(map[string]bool, len(cas))
	for _, entry := range cas {
		if seenIDs[entry.ID] {
			return fmt.Errorf("trust bundle has duplicate CA id %q", entry.ID)
		}
		seenIDs[entry.ID] = true
		if seenFingerprints[entry.Fingerprint] {
			return fmt.Errorf("trust bundle has duplicate CA fingerprint %s", entry.Fingerprint)
		}
		seenFingerprints[entry.Fingerprint] = true
		if revokedSet[entry.Fingerprint] {
			return fmt.Errorf("trust bundle active CA %s is also revoked", entry.Fingerprint)
		}
		certificate, err := parsePublicCA(entry.PEM)
		if err != nil {
			return fmt.Errorf("trust bundle CA %q: %w", entry.ID, err)
		}
		if fingerprint(certificate.Raw) != entry.Fingerprint {
			return fmt.Errorf("trust bundle CA %q fingerprint does not match its certificate", entry.ID)
		}
		if !certificate.IsCA || !certificate.BasicConstraintsValid {
			return fmt.Errorf("trust bundle CA %q is not a certificate authority", entry.ID)
		}
		if certificate.KeyUsage&x509.KeyUsageCertSign == 0 {
			return fmt.Errorf("trust bundle CA %q cannot sign certificates", entry.ID)
		}
		if now.Before(certificate.NotBefore) || now.After(certificate.NotAfter) {
			return fmt.Errorf("trust bundle CA %q is not valid at the current time", entry.ID)
		}
		if err := certificate.CheckSignatureFrom(certificate); err != nil {
			return fmt.Errorf("trust bundle CA %q has an invalid self-signature", entry.ID)
		}
	}
	return nil
}

func parsePublicCA(certificatePEM string) (*x509.Certificate, error) {
	data := []byte(certificatePEM)
	if containsPrivateKey(data) {
		return nil, errors.New("certificatePem contains private-key material")
	}
	if countOccurrences(certificatePEM, "-----BEGIN CERTIFICATE-----") != 1 ||
		countOccurrences(certificatePEM, "-----END CERTIFICATE-----") != 1 {
		return nil, errors.New("certificatePem must contain exactly one certificate")
	}
	block, rest := pem.Decode(data)
	if block == nil || block.Type != "CERTIFICATE" {
		return nil, errors.New("certificatePem is not a certificate")
	}
	if len(bytes.TrimSpace(rest)) != 0 {
		return nil, errors.New("certificatePem contains trailing data")
	}
	certificate, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		return nil, fmt.Errorf("parse certificate: %w", err)
	}
	return certificate, nil
}

func verifySignature(envelope signedEnvelope) error {
	keyAny, err := x509.ParsePKIXPublicKey(envelope.SPKI)
	if err != nil {
		return fmt.Errorf("parse signer public key: %w", err)
	}
	key, ok := keyAny.(*ecdsa.PublicKey)
	if !ok {
		return errors.New("trust bundle signer public key must be ECDSA")
	}
	digest := sha256.Sum256(append([]byte(Schema+"\n"), envelope.Payload...))
	if !ecdsa.VerifyASN1(key, digest[:], envelope.Signature) {
		return errors.New("trust bundle signature is invalid")
	}
	return nil
}

func decodeTimestamp(fields map[string]json.RawMessage, name string) (time.Time, error) {
	var raw string
	if err := decodeField(fields, name, &raw); err != nil {
		return time.Time{}, err
	}
	if !timestampPattern.MatchString(raw) {
		return time.Time{}, fmt.Errorf("trust bundle %s must be RFC 3339 UTC seconds", name)
	}
	parsed, err := time.Parse(timestampLayout, raw)
	if err != nil {
		return time.Time{}, fmt.Errorf("trust bundle %s: %w", name, err)
	}
	return parsed.UTC(), nil
}

func decodeExactFields(data []byte, required []string) (map[string]json.RawMessage, error) {
	if err := rejectDuplicateKeys(data); err != nil {
		return nil, err
	}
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
	return bytes.Equal(bytes.TrimSpace(raw), []byte("null"))
}

func decodeBase64URL(value string) ([]byte, error) {
	if value == "" {
		return nil, errors.New("value is empty")
	}
	decoded, err := base64.RawURLEncoding.Strict().DecodeString(value)
	if err != nil {
		return nil, errors.New("value must be unpadded base64url")
	}
	if base64.RawURLEncoding.EncodeToString(decoded) != value {
		return nil, errors.New("value is not canonical unpadded base64url")
	}
	return decoded, nil
}

func containsPrivateKey(data []byte) bool {
	return strings.Contains(strings.ToUpper(string(data)), privateKeyMarker)
}

func countOccurrences(text, part string) int {
	count := 0
	for offset := 0; ; {
		index := strings.Index(text[offset:], part)
		if index < 0 {
			return count
		}
		count++
		offset += index + len(part)
	}
}

func fingerprint(data []byte) string {
	digest := sha256.Sum256(data)
	return "sha256:" + hex.EncodeToString(digest[:])
}

func pinMatches(pins []string, signerFingerprint string) bool {
	matched := 0
	for _, pin := range pins {
		matched |= subtle.ConstantTimeCompare([]byte(pin), []byte(signerFingerprint))
	}
	return matched == 1
}

func sameFingerprint(left, right string) bool {
	return subtle.ConstantTimeCompare([]byte(left), []byte(right)) == 1
}

func isPrintableID(id string) bool {
	if id == "" || len(id) > maxCAIDLength {
		return false
	}
	for index := 0; index < len(id); index++ {
		if id[index] < 0x20 || id[index] > 0x7e {
			return false
		}
	}
	return true
}

type jsonFrame struct {
	object    bool
	expectKey bool
	keys      map[string]bool
}

func rejectDuplicateKeys(data []byte) error {
	decoder := json.NewDecoder(bytes.NewReader(data))
	var stack []jsonFrame
	for {
		token, err := decoder.Token()
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil {
			return err
		}
		if delimiter, ok := token.(json.Delim); ok {
			stack, err = applyJSONDelimiter(stack, delimiter)
			if err != nil {
				return err
			}
			continue
		}
		if len(stack) == 0 {
			continue
		}
		top := &stack[len(stack)-1]
		if top.object && top.expectKey {
			key, ok := token.(string)
			if !ok {
				return errors.New("object key must be a string")
			}
			if top.keys[key] {
				return fmt.Errorf("duplicate JSON key %q", key)
			}
			top.keys[key] = true
			top.expectKey = false
			continue
		}
		if top.object {
			top.expectKey = true
		}
	}
}

func applyJSONDelimiter(stack []jsonFrame, delimiter json.Delim) ([]jsonFrame, error) {
	switch delimiter {
	case '{':
		return append(stack, jsonFrame{object: true, expectKey: true, keys: map[string]bool{}}), nil
	case '[':
		return append(stack, jsonFrame{object: false}), nil
	case '}', ']':
		if len(stack) == 0 {
			return stack, fmt.Errorf("unexpected %q", delimiter)
		}
		stack = stack[:len(stack)-1]
		if len(stack) > 0 && stack[len(stack)-1].object {
			stack[len(stack)-1].expectKey = true
		}
		return stack, nil
	default:
		return stack, fmt.Errorf("unexpected delimiter %q", delimiter)
	}
}
