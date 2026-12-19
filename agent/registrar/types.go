// Package registrar implements the publisher agent's virtual registrar
// interception: local DNS interception for one registrar hostname and a
// conventional register/renew/delete HTTP API that declares names to the
// directory.
package registrar

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

const (
	// DefaultLeaseDuration matches the directory's default agent lease window.
	DefaultLeaseDuration = 15 * time.Minute
	defaultSweepInterval = time.Second
	maxActiveNames       = 1024
	maxRecordedNames     = 4096
)

// Config configures the local registrar listeners and credential.
type Config struct {
	Hostname  string
	DNSListen string
	APIListen string
	APIKey    config.Token
}

// DeclarationRequest is one name declaration sent to the directory.
type DeclarationRequest struct {
	Name       string
	Origin     string
	Generation int64
	TTLSeconds int64
}

// Declaration is the directory's fenced answer for a registered or renewed name.
type Declaration struct {
	Name       string
	Origin     string
	Generation int64
	ExpiresAt  int64
}

// Declarer sends register, renew and delete declarations to device B.
type Declarer interface {
	Register(context.Context, DeclarationRequest) (Declaration, error)
	Renew(context.Context, DeclarationRequest) (Declaration, error)
	Delete(context.Context, string, int64) error
}

// Options tune the registrar server clock and lifecycle for production/tests.
type Options struct {
	Clock         func() time.Time
	LeaseDuration time.Duration
	SweepInterval time.Duration
	OnError       func(error)
}

func validateConfig(cfg Config) (Config, error) {
	hostname, err := config.NormalizeHostname(cfg.Hostname)
	if err != nil {
		return Config{}, fmt.Errorf("registrar hostname: %w", err)
	}
	dnsListen, err := config.NormalizeRegistrarListen(cfg.DNSListen, "registrar dnsListen")
	if err != nil {
		return Config{}, err
	}
	apiListen, err := config.NormalizeRegistrarListen(cfg.APIListen, "registrar apiListen")
	if err != nil {
		return Config{}, err
	}
	if err := cfg.APIKey.Validate(); err != nil {
		return Config{}, fmt.Errorf("registrar apiKey: %w", err)
	}
	cfg.Hostname = hostname
	cfg.DNSListen = dnsListen
	cfg.APIListen = apiListen
	return cfg, nil
}

func validateName(raw string) (string, error) {
	name, err := config.NormalizeHostname(raw)
	if err != nil {
		return "", fmt.Errorf("name: %w", err)
	}
	return name, nil
}

func validateOrigin(raw string) (string, error) {
	origin, err := config.NormalizeOrigin(raw)
	if err != nil {
		return "", fmt.Errorf("origin: %w", err)
	}
	return origin, nil
}

func positiveLeaseSeconds(duration time.Duration) (int64, error) {
	if duration <= 0 {
		return 0, errors.New("lease duration must be positive")
	}
	seconds := int64(duration / time.Second)
	if seconds < 1 {
		return 0, errors.New("lease duration must be at least one second")
	}
	return seconds, nil
}
