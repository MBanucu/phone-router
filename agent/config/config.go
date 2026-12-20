package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"strings"

	"github.com/MBanucu/phone-router/agent/egressproxy"
	"github.com/MBanucu/phone-router/agent/trustbundle"
)

const (
	// TokenEnv is the environment variable that may supply the agent token.
	TokenEnv = "PHONE_ROUTER_AGENT_TOKEN"
	// RegistrarKeyEnv may supply the virtual registrar API key.
	RegistrarKeyEnv = "PHONE_ROUTER_REGISTRAR_API_KEY"
	// EgressProxyEnv may supply the opt-in HTTP CONNECT egress proxy URL.
	EgressProxyEnv = "PHONE_ROUTER_EGRESS_PROXY"
	// EgressProxyFileMaxBytes bounds the optional egressProxyFile contents.
	EgressProxyFileMaxBytes = 4096
	// RedactedToken replaces secrets in every rendered configuration.
	RedactedToken = "[REDACTED]"

	maxConfigBytes = 1 << 20
	maxTokenBytes  = 4096
)

// Token is an agent bearer token that never renders its value.
type Token string

// String redacts the token for fmt-style output.
func (Token) String() string { return RedactedToken }

// GoString redacts the token for %#v formatting.
func (Token) GoString() string { return RedactedToken }

const (
	// ProtocolHTTP is the default tunnel transport protocol.
	ProtocolHTTP = "http"
	// ProtocolTCP selects a raw TCP tunnel and TCP local upstream probe.
	ProtocolTCP = "tcp"

	// UpstreamHostModePreserve keeps the client Host header unchanged upstream.
	UpstreamHostModePreserve = "preserve"
	// UpstreamHostModeEndpoint sends the endpoint authority as upstream Host
	// for plain HTTP clients forwarded to HTTPS tunnel leases.
	UpstreamHostModeEndpoint = "endpoint"
)

// Service is one local service the agent will tunnel and register.
type Service struct {
	Name             string `json:"name"`
	LocalPort        int    `json:"localPort"`
	Provider         string `json:"provider"`
	Protocol         string `json:"protocol,omitempty"`
	OnDemand         bool   `json:"onDemand,omitempty"`
	Publish          bool   `json:"publish,omitempty"`
	UpstreamHostMode string `json:"upstreamHostMode,omitempty"`
}

// EffectiveProtocol returns the configured transport protocol, defaulting to HTTP.
func (s Service) EffectiveProtocol() string {
	if s.Protocol == "" {
		return ProtocolHTTP
	}
	return s.Protocol
}

// EffectiveUpstreamHostMode returns the configured upstream Host policy,
// defaulting to preserving the client Host header.
func (s Service) EffectiveUpstreamHostMode() string {
	if s.UpstreamHostMode == "" {
		return UpstreamHostModePreserve
	}
	return s.UpstreamHostMode
}

// ResolverConfig tunes the compliant local DNS resolver mode.
type ResolverConfig struct {
	Listen   string `json:"listen"`
	Suffix   string `json:"suffix"`
	Upstream string `json:"upstream"`
	Answer   string `json:"answer,omitempty"`
}

// RegistrarConfig configures the publisher's local DNS interception and
// conventional registrar API on device A.
type RegistrarConfig struct {
	Hostname   string `json:"hostname"`
	DNSListen  string `json:"dnsListen"`
	APIListen  string `json:"apiListen"`
	APIKeyFile string `json:"apiKeyFile,omitempty"`
	APIKey     Token  `json:"-"`
}

// TrustConfig configures directory trust bundle verification settings.
type TrustConfig struct {
	BootstrapPins []string `json:"bootstrapPins"`
	BundleURL     string   `json:"bundleUrl,omitempty"`
}

// QuicConfig configures the optional QUIC data-plane transport (decision 0168).
// Client roles (resolver and local-proxy) read Mode. Publisher roles enable
// QUIC with a loopback UDP Listen address plus certificate and key file paths.
type QuicConfig struct {
	Mode     string `json:"mode,omitempty"`
	Listen   string `json:"listen,omitempty"`
	CertFile string `json:"certFile,omitempty"`
	KeyFile  string `json:"keyFile,omitempty"`
}

// TrustSettings is the validated trust bundle verification configuration.
type TrustSettings struct {
	BundleURL     string
	BootstrapPins []string
}

// Config is the validated runtime configuration for the gadget agent.
type Config struct {
	DirectoryURL    string           `json:"directoryUrl"`
	GadgetID        string           `json:"gadgetId"`
	TokenFile       string           `json:"tokenFile,omitempty"`
	Registrar       *RegistrarConfig `json:"registrar,omitempty"`
	EgressProxy     string           `json:"egressProxy,omitempty"`
	EgressProxyFile string           `json:"egressProxyFile,omitempty"`
	NoProxy         string           `json:"noProxy,omitempty"`
	Services        []Service        `json:"services"`
	Resolver        *ResolverConfig  `json:"resolver,omitempty"`
	Trust           *TrustConfig     `json:"trust,omitempty"`
	Quic            *QuicConfig      `json:"quic,omitempty"`
	Token           Token            `json:"-"`
	Warnings        []string         `json:"-"`
}

type redactedRegistrar struct {
	Hostname   string `json:"hostname"`
	DNSListen  string `json:"dnsListen"`
	APIListen  string `json:"apiListen"`
	APIKeyFile string `json:"apiKeyFile,omitempty"`
	APIKey     string `json:"apiKey"`
}

type redactedConfig struct {
	DirectoryURL    string             `json:"directoryUrl"`
	GadgetID        string             `json:"gadgetId"`
	TokenFile       string             `json:"tokenFile,omitempty"`
	Registrar       *redactedRegistrar `json:"registrar,omitempty"`
	EgressProxy     string             `json:"egressProxy,omitempty"`
	EgressProxyFile string             `json:"egressProxyFile,omitempty"`
	NoProxy         string             `json:"noProxy,omitempty"`
	Token           string             `json:"token"`
	Services        []Service          `json:"services"`
	Resolver        *ResolverConfig    `json:"resolver,omitempty"`
	Trust           *TrustConfig       `json:"trust,omitempty"`
	Quic            *QuicConfig        `json:"quic,omitempty"`
}

// RedactedJSON renders the configuration with the token replaced by a marker.
func (c Config) RedactedJSON() ([]byte, error) {
	var registrar *redactedRegistrar
	if c.Registrar != nil {
		registrar = &redactedRegistrar{
			Hostname:   c.Registrar.Hostname,
			DNSListen:  c.Registrar.DNSListen,
			APIListen:  c.Registrar.APIListen,
			APIKeyFile: c.Registrar.APIKeyFile,
			APIKey:     RedactedToken,
		}
	}
	view := redactedConfig{
		DirectoryURL:    c.DirectoryURL,
		GadgetID:        c.GadgetID,
		TokenFile:       c.TokenFile,
		Registrar:       registrar,
		EgressProxy:     egressproxy.Redact(c.EgressProxy),
		EgressProxyFile: c.EgressProxyFile,
		NoProxy:         c.NoProxy,
		Token:           RedactedToken,
		Services:        c.Services,
		Resolver:        c.Resolver,
		Trust:           c.Trust,
		Quic:            c.Quic,
	}
	rendered, err := json.MarshalIndent(view, "", "  ")
	if err != nil {
		return nil, fmt.Errorf("render redacted config: %w", err)
	}
	return rendered, nil
}

// Load reads, validates and resolves the token for a config file. The token is
// taken from TokenEnv or a file referenced by tokenFile, never from argv.
func Load(path string, getenv func(string) string) (Config, error) {
	if getenv == nil {
		getenv = os.Getenv
	}
	if strings.TrimSpace(path) == "" {
		return Config{}, errors.New("config path must not be empty")
	}
	data, configInfo, err := readLimitedWithInfo(path, maxConfigBytes)
	if err != nil {
		return Config{}, fmt.Errorf("read config %s: %w", path, err)
	}
	cfg, err := decodeConfig(data)
	if err != nil {
		return Config{}, fmt.Errorf("parse config %s: %w", path, err)
	}
	if cfg.EgressProxy != "" && cfg.EgressProxyFile != "" {
		return Config{}, fmt.Errorf(
			"invalid config %s: set only one of egressProxy or egressProxyFile", path)
	}
	if envProxy := getenv(EgressProxyEnv); envProxy != "" {
		if cfg.EgressProxy != "" || cfg.EgressProxyFile != "" {
			cfg.Warnings = append(
				cfg.Warnings,
				EgressProxyEnv+" overrides egressProxy or egressProxyFile from config")
		}
		cfg.EgressProxy = envProxy
	} else if cfg.EgressProxyFile != "" {
		proxyValue, warning, err := loadEgressProxyFile(filepath.Dir(path), cfg.EgressProxyFile)
		if err != nil {
			return Config{}, fmt.Errorf("invalid config %s: %w", path, err)
		}
		cfg.EgressProxy = proxyValue
		if warning != "" {
			cfg.Warnings = append(cfg.Warnings, warning)
		}
	} else if cfg.EgressProxy != "" {
		if warning := inlineEgressProxyWarning(path, cfg.EgressProxy, configInfo.Mode().Perm()); warning != "" {
			cfg.Warnings = append(cfg.Warnings, warning)
		}
	}
	if err := cfg.validate(); err != nil {
		return Config{}, fmt.Errorf("invalid config %s: %w", path, err)
	}
	if err := cfg.resolveToken(filepath.Dir(path), getenv); err != nil {
		return Config{}, fmt.Errorf("invalid config %s: %w", path, err)
	}
	if err := cfg.resolveRegistrarKey(filepath.Dir(path), getenv); err != nil {
		return Config{}, fmt.Errorf("invalid config %s: %w", path, err)
	}
	return cfg, nil
}

// LoadTrustSettings reads only the non-secret trust bundle settings from a
// config file. It does not resolve the agent token or require services.
func LoadTrustSettings(path string) (TrustSettings, error) {
	if strings.TrimSpace(path) == "" {
		return TrustSettings{}, errors.New("config path must not be empty")
	}
	data, err := readLimited(path, maxConfigBytes)
	if err != nil {
		return TrustSettings{}, fmt.Errorf("read config %s: %w", path, err)
	}
	cfg, err := decodeConfig(data)
	if err != nil {
		return TrustSettings{}, fmt.Errorf("parse config %s: %w", path, err)
	}
	if cfg.Trust == nil {
		return TrustSettings{}, fmt.Errorf("invalid config %s: trust block is required", path)
	}
	directoryURL, err := NormalizeDirectoryURL(cfg.DirectoryURL)
	if err != nil {
		return TrustSettings{}, fmt.Errorf("invalid config %s: %w", path, err)
	}
	if err := validateTrust(cfg.Trust, directoryURL); err != nil {
		return TrustSettings{}, fmt.Errorf("invalid config %s: trust: %w", path, err)
	}
	return TrustSettings{
		BundleURL:     effectiveTrustBundleURL(cfg.Trust.BundleURL, directoryURL),
		BootstrapPins: append([]string(nil), cfg.Trust.BootstrapPins...),
	}, nil
}

func validateTrust(trust *TrustConfig, directoryURL string) error {
	if trust == nil {
		return nil
	}
	if err := trustbundle.ValidatePins(trust.BootstrapPins); err != nil {
		return err
	}
	if trust.BundleURL == "" {
		return nil
	}
	normalized, err := normalizeTrustBundleURL(trust.BundleURL)
	if err != nil {
		return err
	}
	trust.BundleURL = normalized
	return nil
}

func effectiveTrustBundleURL(configured, directoryURL string) string {
	if configured != "" {
		return configured
	}
	return strings.TrimSuffix(directoryURL, "/") + "/_trust/bundle"
}

func normalizeTrustBundleURL(raw string) (string, error) {
	if len(raw) > maxDirectoryURLLength {
		return "", fmt.Errorf("bundleUrl must be at most %d characters", maxDirectoryURLLength)
	}
	if hasUnsafeURLCharacter(raw) {
		return "", errors.New("bundleUrl must not contain whitespace or control characters")
	}
	if strings.ContainsAny(raw, "?#") {
		return "", errors.New("bundleUrl must not include a query or fragment")
	}
	parsed, err := url.Parse(raw)
	if err != nil {
		return "", fmt.Errorf("bundleUrl is invalid: %w", err)
	}
	scheme := strings.ToLower(parsed.Scheme)
	if scheme != "https" && scheme != "http" {
		return "", errors.New("bundleUrl must use https or http")
	}
	if parsed.Opaque != "" || parsed.User != nil {
		return "", errors.New("bundleUrl must not include userinfo")
	}
	if parsed.Host == "" || parsed.Hostname() == "" {
		return "", errors.New("bundleUrl must include a host")
	}
	if strings.HasSuffix(parsed.Host, ":") {
		return "", errors.New("bundleUrl must not have an empty port")
	}
	host := parsed.Hostname()
	if err := validateHost(host); err != nil {
		return "", fmt.Errorf("bundleUrl %w", err)
	}
	if err := validatePort(parsed.Port()); err != nil {
		return "", fmt.Errorf("bundleUrl %w", err)
	}
	if scheme == "http" && !isLocalHost(host) {
		return "", errors.New("bundleUrl must use https unless the host is loopback, private or local")
	}
	if parsed.Path == "" {
		return scheme + "://" + strings.ToLower(parsed.Host) + "/_trust/bundle", nil
	}
	return scheme + "://" + strings.ToLower(parsed.Host) + parsed.EscapedPath(), nil
}

func loadEgressProxyFile(configDir, configured string) (string, string, error) {
	path, err := egressProxyFilePath(configDir, configured)
	if err != nil {
		return "", "", fmt.Errorf("invalid egressProxyFile: %w", err)
	}
	linkInfo, err := os.Lstat(path)
	if err != nil {
		return "", "", fmt.Errorf("read egressProxyFile %s: %w", configured, err)
	}
	if linkInfo.Mode()&os.ModeSymlink != 0 {
		return "", "", fmt.Errorf("egressProxyFile %s must not be a symlink", configured)
	}
	if !linkInfo.Mode().IsRegular() {
		return "", "", fmt.Errorf("egressProxyFile %s must be a regular file", configured)
	}
	data, info, err := readLimitedWithInfo(path, EgressProxyFileMaxBytes)
	if err != nil {
		return "", "", fmt.Errorf("read egressProxyFile %s: %w", configured, err)
	}
	if !os.SameFile(linkInfo, info) {
		return "", "", fmt.Errorf("egressProxyFile %s changed while opening", configured)
	}
	value := strings.TrimRight(string(data), "\r\n")
	if strings.TrimSpace(value) != value || value == "" {
		return "", "", errors.New("egressProxyFile must contain one non-empty proxy URL without surrounding whitespace")
	}
	warning := ""
	if permissions := info.Mode().Perm(); permissions&0o077 != 0 {
		warning = fmt.Sprintf(
			"egressProxyFile %s has permissions %04o; restrict the file to 0600",
			configured,
			permissions)
	}
	return value, warning, nil
}

func egressProxyFilePath(configDir, configured string) (string, error) {
	if strings.TrimSpace(configured) == "" {
		return "", errors.New("egressProxyFile must not be blank")
	}
	if strings.ContainsRune(configured, 0) {
		return "", errors.New("egressProxyFile must not contain a NUL byte")
	}
	if configured == "~" || strings.HasPrefix(configured, "~/") {
		home, err := os.UserHomeDir()
		if err != nil {
			return "", fmt.Errorf("resolve egressProxyFile home directory: %w", err)
		}
		if configured == "~" {
			return home, nil
		}
		return filepath.Join(home, configured[2:]), nil
	}
	if filepath.IsAbs(configured) {
		return configured, nil
	}
	return filepath.Join(configDir, configured), nil
}

func inlineEgressProxyWarning(configPath, proxyURL string, permissions os.FileMode) string {
	parsed, err := url.Parse(proxyURL)
	if err != nil || parsed.User == nil {
		return ""
	}
	warning := "egressProxy contains credentials in the config file; prefer " +
		EgressProxyEnv + " or egressProxyFile with permissions 0600"
	if permissions&0o077 != 0 {
		warning = fmt.Sprintf(
			"%s; config file %s has permissions %04o and must be restricted to 0600",
			warning,
			configPath,
			permissions)
	}
	return warning
}

func (c *Config) resolveToken(configDir string, getenv func(string) string) error {
	if envToken := getenv(TokenEnv); envToken != "" {
		token, err := validateToken(envToken)
		if err != nil {
			return fmt.Errorf("%s: %w", TokenEnv, err)
		}
		c.Token = Token(token)
		return nil
	}
	if c.TokenFile == "" {
		return fmt.Errorf("token is required: set %s or tokenFile", TokenEnv)
	}
	path, err := tokenFilePath(configDir, c.TokenFile)
	if err != nil {
		return err
	}
	data, err := readLimited(path, maxTokenBytes)
	if err != nil {
		return fmt.Errorf("read tokenFile %s: %w", c.TokenFile, err)
	}
	token, err := validateToken(strings.TrimRight(string(data), "\r\n"))
	if err != nil {
		return fmt.Errorf("tokenFile %s: %w", c.TokenFile, err)
	}
	c.Token = Token(token)
	return nil
}

func (c *Config) resolveRegistrarKey(configDir string, getenv func(string) string) error {
	if c.Registrar == nil {
		return nil
	}
	if envKey := getenv(RegistrarKeyEnv); envKey != "" {
		key, err := validateToken(envKey)
		if err != nil {
			return fmt.Errorf("%s: %w", RegistrarKeyEnv, err)
		}
		c.Registrar.APIKey = Token(key)
		return nil
	}
	if c.Registrar.APIKeyFile == "" {
		return fmt.Errorf("registrar apiKey is required: set %s or registrar.apiKeyFile", RegistrarKeyEnv)
	}
	path, err := tokenFilePath(configDir, c.Registrar.APIKeyFile)
	if err != nil {
		return fmt.Errorf("invalid registrar apiKeyFile: %w", err)
	}
	data, err := readLimited(path, maxTokenBytes)
	if err != nil {
		return fmt.Errorf("read registrar apiKeyFile %s: %w", c.Registrar.APIKeyFile, err)
	}
	key, err := validateToken(strings.TrimRight(string(data), "\r\n"))
	if err != nil {
		return fmt.Errorf("registrar apiKeyFile %s: %w", c.Registrar.APIKeyFile, err)
	}
	c.Registrar.APIKey = Token(key)
	return nil
}

func tokenFilePath(configDir, configured string) (string, error) {
	if strings.TrimSpace(configured) == "" {
		return "", errors.New("tokenFile must not be blank")
	}
	if strings.ContainsRune(configured, 0) {
		return "", errors.New("tokenFile must not contain a NUL byte")
	}
	if configured == "~" || strings.HasPrefix(configured, "~/") {
		home, err := os.UserHomeDir()
		if err != nil {
			return "", fmt.Errorf("resolve tokenFile home directory: %w", err)
		}
		if configured == "~" {
			return home, nil
		}
		return filepath.Join(home, configured[2:]), nil
	}
	if filepath.IsAbs(configured) {
		return configured, nil
	}
	return filepath.Join(configDir, configured), nil
}

// Validate checks that the token is a bounded printable ASCII secret.
func (t Token) Validate() error {
	_, err := validateToken(string(t))
	return err
}

func validateToken(raw string) (string, error) {
	if raw == "" {
		return "", errors.New("token must not be empty")
	}
	if len(raw) > maxTokenBytes {
		return "", fmt.Errorf("token must be at most %d bytes", maxTokenBytes)
	}
	for index := 0; index < len(raw); index++ {
		character := raw[index]
		if character <= 0x20 || character >= 0x7f {
			return "", errors.New("token must be printable ASCII without whitespace or control characters")
		}
	}
	return raw, nil
}

func readLimited(path string, limit int) ([]byte, error) {
	data, _, err := readLimitedWithInfo(path, limit)
	return data, err
}

func readLimitedWithInfo(path string, limit int) ([]byte, os.FileInfo, error) {
	file, err := os.Open(path)
	if err != nil {
		return nil, nil, err
	}
	defer file.Close()
	info, err := file.Stat()
	if err != nil {
		return nil, nil, err
	}
	data, err := io.ReadAll(io.LimitReader(file, int64(limit)+1))
	if err != nil {
		return nil, nil, err
	}
	if len(data) > limit {
		return nil, nil, fmt.Errorf("file exceeds %d bytes", limit)
	}
	return data, info, nil
}
