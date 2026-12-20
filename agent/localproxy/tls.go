package localproxy

import (
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const (
	caCertificateFileName = "ca-cert.pem"
	maxCertificateBytes   = 64 << 10
	maxPrivateKeyBytes    = 16 << 10
)

type certificateStore struct {
	dir string
}

func newCertificateStore(dir string) (*certificateStore, error) {
	if strings.TrimSpace(dir) == "" {
		return nil, errors.New("TLS certificate directory is required")
	}
	if strings.TrimSpace(dir) != dir {
		return nil, errors.New("TLS certificate directory must not contain surrounding whitespace")
	}
	if strings.ContainsRune(dir, 0) {
		return nil, errors.New("TLS certificate directory must not contain a NUL byte")
	}
	info, err := os.Stat(dir)
	if err != nil {
		return nil, fmt.Errorf("inspect TLS certificate directory: %w", err)
	}
	if !info.IsDir() {
		return nil, errors.New("TLS certificate directory must be a directory")
	}
	store := &certificateStore{dir: dir}
	if _, err := store.loadCACertificate(time.Now()); err != nil {
		return nil, err
	}
	return store, nil
}

func (s *certificateStore) certificateFor(name string, now time.Time) (tls.Certificate, error) {
	if !isSafeCertificateName(name) {
		return tls.Certificate{}, errors.New("certificate name is invalid")
	}
	caCertificate, err := s.loadCACertificate(now)
	if err != nil {
		return tls.Certificate{}, err
	}
	certificatePEM, err := readCertificateFile(filepath.Join(s.dir, name+".cert.pem"))
	if err != nil {
		return tls.Certificate{}, fmt.Errorf("load leaf certificate: %w", err)
	}
	keyPEM, err := readPrivateKeyFile(filepath.Join(s.dir, name+".key.pem"))
	if err != nil {
		return tls.Certificate{}, fmt.Errorf("load leaf private key: %w", err)
	}
	pair, err := tls.X509KeyPair(certificatePEM, keyPEM)
	if err != nil {
		return tls.Certificate{}, fmt.Errorf("load leaf key pair: %w", err)
	}
	leaf, err := x509.ParseCertificate(pair.Certificate[0])
	if err != nil {
		return tls.Certificate{}, fmt.Errorf("parse leaf certificate: %w", err)
	}
	if err := validateLeafCertificate(leaf, caCertificate, name, now); err != nil {
		return tls.Certificate{}, fmt.Errorf("leaf certificate: %w", err)
	}
	return pair, nil
}

func (s *certificateStore) loadCACertificate(now time.Time) (*x509.Certificate, error) {
	data, err := readCertificateFile(filepath.Join(s.dir, caCertificateFileName))
	if err != nil {
		return nil, fmt.Errorf("load CA certificate: %w", err)
	}
	certificate, err := parseCertificatePEM(data)
	if err != nil {
		return nil, fmt.Errorf("load CA certificate: %w", err)
	}
	if !certificate.IsCA || !certificate.BasicConstraintsValid {
		return nil, errors.New("CA certificate is not a valid certificate authority")
	}
	if certificate.KeyUsage&x509.KeyUsageCertSign == 0 {
		return nil, errors.New("CA certificate does not permit certificate signing")
	}
	if now.Before(certificate.NotBefore) || now.After(certificate.NotAfter) {
		return nil, errors.New("CA certificate is not valid at the current time")
	}
	return certificate, nil
}

func validateLeafCertificate(
	leaf *x509.Certificate,
	caCertificate *x509.Certificate,
	name string,
	now time.Time,
) error {
	if now.Before(leaf.NotBefore) || now.After(leaf.NotAfter) {
		return errors.New("is not valid at the current time")
	}
	if err := leaf.VerifyHostname(name); err != nil {
		return fmt.Errorf("does not cover %s: %w", name, err)
	}
	if !allowsServerAuth(leaf) {
		return errors.New("does not allow server authentication")
	}
	if err := leaf.CheckSignatureFrom(caCertificate); err != nil {
		return fmt.Errorf("is not signed by the local CA: %w", err)
	}
	return nil
}

func allowsServerAuth(leaf *x509.Certificate) bool {
	for _, usage := range leaf.ExtKeyUsage {
		if usage == x509.ExtKeyUsageServerAuth || usage == x509.ExtKeyUsageAny {
			return true
		}
	}
	return false
}

func parseCertificatePEM(data []byte) (*x509.Certificate, error) {
	block, _ := pem.Decode(data)
	if block == nil || block.Type != "CERTIFICATE" {
		return nil, errors.New("file does not contain a certificate PEM block")
	}
	certificate, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		return nil, fmt.Errorf("parse certificate: %w", err)
	}
	return certificate, nil
}

func isSafeCertificateName(name string) bool {
	if name == "" || name == "." || name == ".." {
		return false
	}
	if strings.ContainsAny(name, "/\\\x00") {
		return false
	}
	return filepath.Base(name) == name
}

func readCertificateFile(path string) ([]byte, error) {
	info, err := os.Lstat(path)
	if err != nil {
		return nil, err
	}
	if info.Mode()&os.ModeSymlink != 0 {
		return nil, errors.New("certificate file must not be a symlink")
	}
	if !info.Mode().IsRegular() {
		return nil, errors.New("certificate file must be a regular file")
	}
	return readBoundedFile(path, info, maxCertificateBytes)
}

func readPrivateKeyFile(path string) ([]byte, error) {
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
	return readBoundedFile(path, info, maxPrivateKeyBytes)
}

func readBoundedFile(path string, info os.FileInfo, limit int) ([]byte, error) {
	if info.Size() > int64(limit) {
		return nil, fmt.Errorf("file exceeds %d bytes", limit)
	}
	file, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer file.Close()
	data, err := io.ReadAll(io.LimitReader(file, int64(limit)+1))
	if err != nil {
		return nil, err
	}
	if len(data) > limit {
		return nil, fmt.Errorf("file exceeds %d bytes", limit)
	}
	return data, nil
}
