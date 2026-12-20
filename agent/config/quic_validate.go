package config

import (
	"errors"
	"fmt"
	"net"
	"strings"
)

// validateQuic checks the optional QUIC configuration block.
func validateQuic(quic *QuicConfig) error {
	if quic == nil {
		return nil
	}
	switch quic.Mode {
	case "", "auto", "off", "require":
	default:
		return fmt.Errorf("mode must be %q, %q or %q: %q", "auto", "off", "require", quic.Mode)
	}
	if quic.Mode != "" {
		quic.Mode = strings.ToLower(quic.Mode)
	}
	if strings.TrimSpace(quic.Listen) != quic.Listen {
		return errors.New("listen must not contain surrounding whitespace")
	}
	if quic.Listen != "" {
		if hasUnsafeURLCharacter(quic.Listen) {
			return errors.New("listen must not contain whitespace or control characters")
		}
		host, port, err := net.SplitHostPort(quic.Listen)
		if err != nil {
			return fmt.Errorf("listen must be host:port: %w", err)
		}
		if host == "" {
			return errors.New("listen host is required")
		}
		if !isLocalHost(host) {
			return fmt.Errorf("listen host must be local or private: %q", host)
		}
		if err := validateRequiredPort(port); err != nil {
			return fmt.Errorf("listen %w", err)
		}
		quic.Listen = net.JoinHostPort(strings.ToLower(host), port)
	}
	if strings.ContainsRune(quic.CertFile, 0) {
		return errors.New("certFile must not contain a NUL byte")
	}
	if strings.ContainsRune(quic.KeyFile, 0) {
		return errors.New("keyFile must not contain a NUL byte")
	}
	if (quic.CertFile == "") != (quic.KeyFile == "") {
		return errors.New("certFile and keyFile must be set together")
	}
	if quic.Listen != "" && (quic.CertFile == "" || quic.KeyFile == "") {
		return errors.New("listen requires certFile and keyFile")
	}
	return nil
}
