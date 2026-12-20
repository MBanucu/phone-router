package config

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"strconv"
	"strings"

	"github.com/MBanucu/phone-router/agent/egressproxy"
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
	if c.Resolver != nil {
		if err := validateResolver(c.Resolver); err != nil {
			return fmt.Errorf("resolver: %w", err)
		}
	}
	if err := validateRegistrar(c.Registrar); err != nil {
		return err
	}
	if err := validateEgressProxy(&c.EgressProxy); err != nil {
		return err
	}
	if err := validateTrust(c.Trust, directoryURL); err != nil {
		return fmt.Errorf("trust: %w", err)
	}
	if err := validateQuic(c.Quic); err != nil {
		return fmt.Errorf("quic: %w", err)
	}
	if c.Resolver != nil && len(c.Services) == 0 {
		return nil
	}
	if err := validateServices(c.Services); err != nil {
		return err
	}
	return validatePublishedServices(c.Services, c.Registrar)
}

func validatePublishedServices(services []Service, registrar *RegistrarConfig) error {
	for index, service := range services {
		if !service.Publish {
			continue
		}
		if registrar == nil {
			return fmt.Errorf("services[%d]: publish requires registrar config", index)
		}
		normalized, err := NormalizeHostname(service.Name)
		if err != nil {
			return fmt.Errorf("services[%d]: publish name: %w", index, err)
		}
		if normalized != service.Name {
			return fmt.Errorf(
				"services[%d]: publish name must be a normalized lowercase hostname: %q",
				index,
				service.Name)
		}
		if !strings.Contains(normalized, ".") {
			return fmt.Errorf(
				"services[%d]: publish name must include a directory suffix: %q", index, service.Name)
		}
	}
	return nil
}

func validateResolver(resolver *ResolverConfig) error {
	if err := validateResolverListen(&resolver.Listen); err != nil {
		return err
	}
	if err := validateResolverSuffix(&resolver.Suffix); err != nil {
		return err
	}
	if err := validateResolverUpstream(&resolver.Upstream); err != nil {
		return err
	}
	return validateResolverAnswer(&resolver.Answer)
}

func validateResolverListen(raw *string) error {
	if *raw == "" {
		return errors.New("listen is required")
	}
	if strings.TrimSpace(*raw) != *raw || hasUnsafeURLCharacter(*raw) {
		return errors.New("listen must not contain whitespace or control characters")
	}
	host, port, err := net.SplitHostPort(*raw)
	if err != nil {
		return fmt.Errorf("listen must be host:port: %w", err)
	}
	if host == "" {
		return errors.New("listen host must be loopback, not wildcard")
	}
	if err := validateRequiredPort(port); err != nil {
		return fmt.Errorf("listen %w", err)
	}
	if !isLoopbackHost(host) {
		return fmt.Errorf("listen host must be loopback: %q", host)
	}
	*raw = net.JoinHostPort(strings.ToLower(host), port)
	return nil
}

func validateResolverSuffix(raw *string) error {
	if strings.TrimSpace(*raw) != *raw || hasUnsafeURLCharacter(*raw) {
		return errors.New("suffix must not contain whitespace or control characters")
	}
	trimmed := strings.TrimSuffix(strings.TrimPrefix(*raw, "."), ".")
	if trimmed == "" {
		return errors.New("suffix is required")
	}
	if len(trimmed) > 253 {
		return errors.New("suffix must be at most 253 characters")
	}
	lowered := strings.ToLower(trimmed)
	for _, label := range strings.Split(lowered, ".") {
		if err := validateHostLabel(label); err != nil {
			return fmt.Errorf("suffix %w", err)
		}
	}
	*raw = lowered
	return nil
}

func validateResolverUpstream(raw *string) error {
	if *raw == "" {
		return errors.New("upstream is required")
	}
	if strings.TrimSpace(*raw) != *raw || hasUnsafeURLCharacter(*raw) {
		return errors.New("upstream must not contain whitespace or control characters")
	}
	if strings.Contains(*raw, "://") {
		return validateResolverDoH(raw)
	}
	host, port, err := net.SplitHostPort(*raw)
	if err != nil {
		return fmt.Errorf("upstream must be host:port or an http(s) DoH URL: %w", err)
	}
	if host == "" {
		return errors.New("upstream host is required")
	}
	if err := validateRequiredPort(port); err != nil {
		return fmt.Errorf("upstream %w", err)
	}
	if err := validateHost(host); err != nil {
		return fmt.Errorf("upstream %w", err)
	}
	*raw = net.JoinHostPort(strings.ToLower(host), port)
	return nil
}

func validateResolverDoH(raw *string) error {
	if len(*raw) > maxDirectoryURLLength {
		return fmt.Errorf("upstream must be at most %d characters", maxDirectoryURLLength)
	}
	parsed, err := url.Parse(*raw)
	if err != nil {
		return errors.New("upstream must be a valid DNS host:port or http(s) DoH URL")
	}
	scheme := strings.ToLower(parsed.Scheme)
	if scheme != "https" && scheme != "http" {
		return errors.New("upstream DoH URL must use https or http")
	}
	if parsed.Opaque != "" || parsed.User != nil || parsed.Host == "" || parsed.Hostname() == "" {
		return errors.New("upstream DoH URL must be a URL without userinfo and with a host")
	}
	if parsed.RawQuery != "" || parsed.Fragment != "" {
		return errors.New("upstream DoH URL must not include a query or fragment")
	}
	if parsed.Path == "" || parsed.Path == "/" {
		return errors.New("upstream DoH URL must include a DoH path such as /dns-query")
	}
	host := parsed.Hostname()
	if err := validateHost(host); err != nil {
		return fmt.Errorf("upstream DoH URL %w", err)
	}
	if err := validatePort(parsed.Port()); err != nil {
		return fmt.Errorf("upstream DoH URL %w", err)
	}
	if scheme == "http" && !isLoopbackHost(host) {
		return errors.New("upstream DoH URL must use https unless the host is loopback")
	}
	*raw = scheme + "://" + strings.ToLower(parsed.Host) + parsed.EscapedPath()
	return nil
}

func validateResolverAnswer(raw *string) error {
	if *raw == "" {
		*raw = "127.0.0.1"
		return nil
	}
	if strings.TrimSpace(*raw) != *raw || hasUnsafeURLCharacter(*raw) {
		return errors.New("answer must not contain whitespace or control characters")
	}
	ip := net.ParseIP(*raw)
	if ip == nil {
		return fmt.Errorf("answer must be an IP address: %q", *raw)
	}
	*raw = ip.String()
	return nil
}

func validateRequiredPort(port string) error {
	if port == "" {
		return errors.New("port is required")
	}
	if err := validatePort(port); err != nil {
		return err
	}
	value, err := strconv.Atoi(port)
	if err != nil || value < 1 || value > 65535 {
		return errors.New("port must be between 1 and 65535")
	}
	return nil
}

func isLoopbackHost(host string) bool {
	if strings.EqualFold(host, "localhost") {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

func validateEgressProxy(raw *string) error {
	if *raw == "" {
		return nil
	}
	normalized, err := egressproxy.Normalize(*raw)
	if err != nil {
		return fmt.Errorf("egressProxy: %w", err)
	}
	*raw = normalized
	return nil
}

func validateRegistrar(registrar *RegistrarConfig) error {
	if registrar == nil {
		return nil
	}
	hostname, err := NormalizeHostname(registrar.Hostname)
	if err != nil {
		return fmt.Errorf("registrar hostname: %w", err)
	}
	registrar.Hostname = hostname
	dnsListen, err := NormalizeRegistrarListen(registrar.DNSListen, "registrar dnsListen")
	if err != nil {
		return err
	}
	registrar.DNSListen = dnsListen
	apiListen, err := NormalizeRegistrarListen(registrar.APIListen, "registrar apiListen")
	if err != nil {
		return err
	}
	registrar.APIListen = apiListen
	if strings.ContainsRune(registrar.APIKeyFile, 0) {
		return errors.New("registrar apiKeyFile must not contain a NUL byte")
	}
	return nil
}

// NormalizeHostname validates a lowercase DNS hostname used for directory names
// and the intercepted registrar hostname.
func NormalizeHostname(raw string) (string, error) {
	if raw == "" {
		return "", errors.New("hostname is required")
	}
	if len(raw) > 253 {
		return "", errors.New("hostname must be at most 253 characters")
	}
	if hasUnsafeURLCharacter(raw) {
		return "", errors.New("hostname must not contain whitespace or control characters")
	}
	trimmed := strings.TrimSuffix(raw, ".")
	lower := strings.ToLower(trimmed)
	labels := strings.Split(lower, ".")
	if len(labels) == 0 || lower == "" {
		return "", errors.New("hostname must have at least one label")
	}
	for _, label := range labels {
		if len(label) == 0 || len(label) > 63 {
			return "", fmt.Errorf("hostname has an invalid label: %q", raw)
		}
		if label[0] == '-' || label[len(label)-1] == '-' {
			return "", fmt.Errorf("hostname has a label starting or ending with '-': %q", raw)
		}
		for index := 0; index < len(label); index++ {
			character := label[index]
			if !isASCIIAlphaNumeric(character) && character != '-' {
				return "", fmt.Errorf("hostname has an invalid character: %q", raw)
			}
		}
	}
	return lower, nil
}

// NormalizeRegistrarListen validates that a registrar listener binds IPv4
// loopback only and uses an explicit non-zero port.
func NormalizeRegistrarListen(raw, fieldName string) (string, error) {
	if strings.TrimSpace(raw) == "" {
		return "", fmt.Errorf("%s is required", fieldName)
	}
	if hasUnsafeURLCharacter(raw) {
		return "", fmt.Errorf("%s must not contain whitespace or control characters", fieldName)
	}
	host, port, err := net.SplitHostPort(raw)
	if err != nil {
		return "", fmt.Errorf("%s must be 127.0.0.1:<port>: %w", fieldName, err)
	}
	if host != "127.0.0.1" {
		return "", fmt.Errorf("%s must bind loopback 127.0.0.1: %q", fieldName, raw)
	}
	if port == "" {
		return "", fmt.Errorf("%s requires a port", fieldName)
	}
	for index := 0; index < len(port); index++ {
		if port[index] < '0' || port[index] > '9' {
			return "", fmt.Errorf("%s has a non-numeric port: %q", fieldName, raw)
		}
	}
	value, err := strconv.Atoi(port)
	if err != nil || value < 1 || value > 65535 {
		return "", fmt.Errorf("%s port must be between 1 and 65535: %q", fieldName, raw)
	}
	return net.JoinHostPort(host, strconv.Itoa(value)), nil
}

// NormalizeOrigin validates the local loopback origin service address a
// publisher declares for one directory name.
func NormalizeOrigin(raw string) (string, error) {
	if strings.TrimSpace(raw) == "" {
		return "", errors.New("origin is required")
	}
	if hasUnsafeURLCharacter(raw) || strings.ContainsAny(raw, "/?#@\\") {
		return "", errors.New("origin must be host:port without scheme, path or userinfo")
	}
	host, port, err := net.SplitHostPort(raw)
	if err != nil {
		return "", fmt.Errorf("origin must be host:port: %w", err)
	}
	if host != "localhost" {
		ip := net.ParseIP(host)
		if ip == nil || !ip.IsLoopback() {
			return "", errors.New("origin must use a loopback host")
		}
	}
	if port == "" {
		return "", errors.New("origin requires a port")
	}
	for index := 0; index < len(port); index++ {
		if port[index] < '0' || port[index] > '9' {
			return "", errors.New("origin has a non-numeric port")
		}
	}
	value, err := strconv.Atoi(port)
	if err != nil || value < 1 || value > 65535 {
		return "", errors.New("origin port must be between 1 and 65535")
	}
	return net.JoinHostPort(host, strconv.Itoa(value)), nil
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
	switch service.UpstreamHostMode {
	case "", UpstreamHostModePreserve, UpstreamHostModeEndpoint:
	default:
		return fmt.Errorf(
			"upstreamHostMode must be %q or %q: %q",
			UpstreamHostModePreserve,
			UpstreamHostModeEndpoint,
			service.UpstreamHostMode)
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
