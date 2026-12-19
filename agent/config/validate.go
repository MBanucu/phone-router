package config

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"strconv"
	"strings"
)

const (
	maxDirectoryURLLength = 2048
	maxIdentifierLength   = 128
	maxServices           = 64
)

var concreteProviders = map[string]bool{
	"cloudflare-quick": true,
	"pinggy":           true,
	"localhost-run":    true,
	"serveo":           true,
	"bore":             true,
	"zrok":             true,
	"tailscale-funnel": true,
	"tailscale-serve":  true,
	"ngrok-direct":     true,
}

var providerProtocols = map[string]map[string]bool{
	"cloudflare-quick": {ProtocolHTTP: true},
	"pinggy":           {ProtocolHTTP: true, ProtocolTCP: true},
	"localhost-run":    {ProtocolHTTP: true},
	"serveo":           {ProtocolHTTP: true},
	"zrok":             {ProtocolHTTP: true},
	"tailscale-serve":  {ProtocolHTTP: true},
}

// Validate checks the configuration fields and normalizes DirectoryURL.
func (c *Config) Validate() error {
	return c.validate()
}

func (c *Config) validate() error {
	directoryURL, err := NormalizeDirectoryURL(c.DirectoryURL)
	if err != nil {
		return err
	}
	c.DirectoryURL = directoryURL
	if err := validateIdentifier("gadgetId", c.GadgetID); err != nil {
		return err
	}
	return validateServices(c.Services)
}

func validateServices(services []Service) error {
	if len(services) == 0 {
		return errors.New("services must contain at least one service")
	}
	if len(services) > maxServices {
		return fmt.Errorf("services must contain at most %d services", maxServices)
	}
	seen := make(map[string]bool, len(services))
	for index, service := range services {
		if err := validateService(service); err != nil {
			return fmt.Errorf("services[%d]: %w", index, err)
		}
		if seen[service.Name] {
			return fmt.Errorf("services[%d]: duplicate service name %q", index, service.Name)
		}
		seen[service.Name] = true
	}
	return nil
}

// ValidateServiceName checks that name is a safe service identifier.
func ValidateServiceName(name string) error {
	return validateIdentifier("service", name)
}

func validateService(service Service) error {
	if err := validateIdentifier("name", service.Name); err != nil {
		return err
	}
	if service.LocalPort < 1 || service.LocalPort > 65535 {
		return fmt.Errorf("localPort must be between 1 and 65535: %d", service.LocalPort)
	}
	if !concreteProviders[service.Provider] {
		return fmt.Errorf("provider must be a concrete tunnel provider: %q", service.Provider)
	}
	protocol := service.EffectiveProtocol()
	if protocol != ProtocolHTTP && protocol != ProtocolTCP {
		return fmt.Errorf("protocol must be %q or %q: %q", ProtocolHTTP, ProtocolTCP, service.Protocol)
	}
	if supported, ok := providerProtocols[service.Provider]; ok && !supported[protocol] {
		return fmt.Errorf("provider %q does not support %s in the Go agent", service.Provider, protocol)
	}
	return nil
}

func validateIdentifier(field, value string) error {
	if value == "" {
		return fmt.Errorf("%s is required", field)
	}
	if len(value) > maxIdentifierLength {
		return fmt.Errorf("%s must be at most %d characters", field, maxIdentifierLength)
	}
	if !isASCIIAlphaNumeric(value[0]) {
		return fmt.Errorf("%s must start with a letter or digit: %q", field, value)
	}
	for index := 0; index < len(value); index++ {
		character := value[index]
		if !isASCIIAlphaNumeric(character) && character != '.' && character != '_' && character != '-' {
			return fmt.Errorf(
				"%s must contain only ASCII letters, digits, '.', '_' or '-': %q", field, value)
		}
	}
	return nil
}

func isASCIIAlphaNumeric(character byte) bool {
	return character >= 'a' && character <= 'z' ||
		character >= 'A' && character <= 'Z' ||
		character >= '0' && character <= '9'
}

// NormalizeDirectoryURL validates a directory origin and returns its canonical form.
func NormalizeDirectoryURL(raw string) (string, error) {
	if raw == "" {
		return "", errors.New("directoryUrl is required")
	}
	if len(raw) > maxDirectoryURLLength {
		return "", fmt.Errorf("directoryUrl must be at most %d characters", maxDirectoryURLLength)
	}
	if hasUnsafeURLCharacter(raw) {
		return "", errors.New("directoryUrl must not contain whitespace or control characters")
	}
	if strings.ContainsAny(raw, "?#") {
		return "", errors.New("directoryUrl must be an origin without query or fragment")
	}
	parsed, err := url.Parse(raw)
	if err != nil {
		return "", fmt.Errorf("directoryUrl is invalid: %w", err)
	}
	scheme := strings.ToLower(parsed.Scheme)
	if scheme != "https" && scheme != "http" {
		return "", errors.New("directoryUrl must use https or http")
	}
	if parsed.Opaque != "" || parsed.User != nil {
		return "", errors.New("directoryUrl must be an origin without userinfo")
	}
	if parsed.Path != "" && parsed.Path != "/" {
		return "", errors.New("directoryUrl must be an origin without a path")
	}
	if parsed.Host == "" || parsed.Hostname() == "" {
		return "", errors.New("directoryUrl must include a host")
	}
	if strings.HasSuffix(parsed.Host, ":") {
		return "", errors.New("directoryUrl must not have an empty port")
	}
	host := parsed.Hostname()
	if err := validateHost(host); err != nil {
		return "", fmt.Errorf("directoryUrl %w", err)
	}
	if err := validatePort(parsed.Port()); err != nil {
		return "", fmt.Errorf("directoryUrl %w", err)
	}
	if scheme == "http" && !isLocalHost(host) {
		return "", errors.New("directoryUrl must use https unless the host is loopback, private or local")
	}
	return scheme + "://" + strings.ToLower(parsed.Host), nil
}

func hasUnsafeURLCharacter(raw string) bool {
	for index := 0; index < len(raw); index++ {
		character := raw[index]
		if character <= 0x20 || character >= 0x7f {
			return true
		}
	}
	return false
}

func validateHost(host string) error {
	if net.ParseIP(host) != nil {
		return nil
	}
	if len(host) > 253 {
		return errors.New("has a host longer than 253 characters")
	}
	if strings.Trim(host, "0123456789.") == "" {
		return errors.New("has an invalid IP address")
	}
	for _, label := range strings.Split(host, ".") {
		if err := validateHostLabel(label); err != nil {
			return err
		}
	}
	return nil
}

func validateHostLabel(label string) error {
	if label == "" || len(label) > 63 {
		return errors.New("has an invalid host label")
	}
	if label[0] == '-' || label[len(label)-1] == '-' {
		return errors.New("has a host label starting or ending with '-'")
	}
	for index := 0; index < len(label); index++ {
		character := label[index]
		if !isASCIIAlphaNumeric(character) && character != '-' {
			return errors.New("has an invalid host character")
		}
	}
	return nil
}

func validatePort(port string) error {
	if port == "" {
		return nil
	}
	for index := 0; index < len(port); index++ {
		if port[index] < '0' || port[index] > '9' {
			return errors.New("has a non-numeric port")
		}
	}
	value, err := strconv.Atoi(port)
	if err != nil || value < 1 || value > 65535 {
		return errors.New("port must be between 1 and 65535")
	}
	return nil
}

func isLocalHost(host string) bool {
	lower := strings.ToLower(host)
	if lower == "localhost" || strings.HasSuffix(lower, ".localhost") || strings.HasSuffix(lower, ".local") {
		return true
	}
	ip := net.ParseIP(host)
	if ip == nil {
		return false
	}
	return ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast()
}
