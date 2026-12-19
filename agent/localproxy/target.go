package localproxy

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"strconv"
	"strings"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const maxHostnameLength = 253

type endpointTarget struct {
	scheme        string
	host          string
	authority     string
	address       string
	tlsServerName string
}

func normalizeHostHeader(value string) (string, error) {
	value = strings.TrimSpace(value)
	if value == "" {
		return "", errors.New("Host header is empty")
	}
	if strings.ContainsAny(value, " \t\r\n/\\@?#") || strings.HasPrefix(value, "[") {
		return "", errors.New("Host header is invalid")
	}
	host := value
	if strings.Count(value, ":") > 1 {
		return "", errors.New("Host header has an invalid port")
	}
	if separator := strings.LastIndexByte(value, ':'); separator >= 0 {
		port := value[separator+1:]
		if err := validatePortText(port); err != nil {
			return "", fmt.Errorf("Host header %w", err)
		}
		host = value[:separator]
	}
	return normalizeHostname(host)
}

func normalizeHostname(raw string) (string, error) {
	if raw == "" {
		return "", errors.New("host name is empty")
	}
	lower := strings.ToLower(raw)
	lower = strings.TrimSuffix(lower, ".")
	if lower == "" || len(lower) > maxHostnameLength {
		return "", errors.New("host name has an invalid length")
	}
	if net.ParseIP(lower) != nil {
		return "", errors.New("host name must not be an IP literal")
	}
	for _, label := range strings.Split(lower, ".") {
		if err := validateHostLabel(label); err != nil {
			return "", err
		}
	}
	return lower, nil
}

func validateHostLabel(label string) error {
	if label == "" || len(label) > 63 {
		return errors.New("host name has an invalid label")
	}
	if label[0] == '-' || label[len(label)-1] == '-' {
		return errors.New("host name label starts or ends with '-'")
	}
	for index := 0; index < len(label); index++ {
		character := label[index]
		if character >= 'a' && character <= 'z' ||
			character >= '0' && character <= '9' ||
			character == '-' {
			continue
		}
		return errors.New("host name contains an invalid character")
	}
	return nil
}

func validateSuffix(suffix string) (string, error) {
	if suffix == "" {
		return "", nil
	}
	if strings.TrimSpace(suffix) != suffix {
		return "", errors.New("suffix must not contain whitespace")
	}
	trimmed := strings.TrimSuffix(strings.TrimPrefix(suffix, "."), ".")
	if trimmed == "" {
		return "", errors.New("suffix must name a domain suffix")
	}
	normalized := strings.ToLower(trimmed)
	if _, err := normalizeHostname(normalized); err != nil {
		return "", fmt.Errorf("suffix: %w", err)
	}
	return "." + normalized, nil
}

// normalizeConfiguredService accepts either a configured service label (demo)
// or a full directory name (demo.dir) and returns the label used for lookup
// allowlisting and per-service options.
func normalizeConfiguredService(name, suffix string) (string, error) {
	lowered := strings.ToLower(name)
	if err := config.ValidateServiceName(lowered); err != nil {
		return "", err
	}
	if suffix == "" || !strings.HasSuffix(lowered, suffix) {
		return lowered, nil
	}
	label := strings.TrimSuffix(lowered, suffix)
	if label == "" {
		return "", errors.New("directory name has no service label")
	}
	if err := config.ValidateServiceName(label); err != nil {
		return "", err
	}
	return label, nil
}

func (s *Server) directoryNameForHost(host string) (string, string, error) {
	service := host
	if s.suffix != "" {
		if !strings.HasSuffix(host, s.suffix) {
			return "", "", fmt.Errorf("host %q does not match suffix %q", host, s.suffix)
		}
		service = strings.TrimSuffix(host, s.suffix)
		if service == "" {
			return "", "", errors.New("host name has no service label")
		}
	}
	if err := config.ValidateServiceName(service); err != nil {
		return "", "", fmt.Errorf("host %q does not name a valid service: %w", host, err)
	}
	if !s.services[service] {
		return "", "", fmt.Errorf("service %q is not configured for local proxy", service)
	}
	if err := config.ValidateServiceName(host); err != nil {
		return "", "", fmt.Errorf("host %q does not name a valid directory name: %w", host, err)
	}
	return host, service, nil
}

func endpointTargetForLookup(service string, lookup resolve.Lookup, nowMillis int64) (endpointTarget, error) {
	if lookup.Service != service {
		return endpointTarget{}, errors.New("directory lookup service does not match requested service")
	}
	if lookup.ExpiresAt <= nowMillis {
		return endpointTarget{}, errors.New("endpoint lease is expired")
	}
	return parseEndpointURL(lookup.Endpoint)
}

func parseEndpointURL(raw string) (endpointTarget, error) {
	if raw == "" {
		return endpointTarget{}, errors.New("endpoint lease URL is empty")
	}
	for index := 0; index < len(raw); index++ {
		if raw[index] <= 0x20 || raw[index] >= 0x7f {
			return endpointTarget{}, errors.New("endpoint lease URL contains whitespace or control characters")
		}
	}
	parsed, err := url.Parse(raw)
	if err != nil {
		return endpointTarget{}, errors.New("endpoint lease URL is invalid")
	}
	scheme := strings.ToLower(parsed.Scheme)
	if scheme != "http" && scheme != "https" {
		return endpointTarget{}, errors.New("endpoint lease URL must use http or https")
	}
	if parsed.Opaque != "" || parsed.User != nil || parsed.Host == "" || parsed.Hostname() == "" {
		return endpointTarget{}, errors.New("endpoint lease URL must be an origin without credentials")
	}
	if parsed.Path != "" && parsed.Path != "/" || parsed.RawQuery != "" || parsed.Fragment != "" {
		return endpointTarget{}, errors.New("endpoint lease URL must not include a path, query or fragment")
	}
	host := strings.ToLower(parsed.Hostname())
	if net.ParseIP(host) == nil {
		host, err = normalizeHostname(host)
		if err != nil {
			return endpointTarget{}, fmt.Errorf("endpoint lease URL %w", err)
		}
	}
	port := parsed.Port()
	if port == "" {
		if scheme == "https" {
			port = "443"
		} else {
			port = "80"
		}
	}
	if err := validatePortText(port); err != nil {
		return endpointTarget{}, fmt.Errorf("endpoint lease URL %w", err)
	}
	return endpointTarget{
		scheme:        scheme,
		host:          host,
		authority:     endpointAuthority(host, scheme, port),
		address:       net.JoinHostPort(host, port),
		tlsServerName: host,
	}, nil
}

func endpointAuthority(host, scheme, port string) string {
	if scheme == "https" && port == "443" || scheme == "http" && port == "80" {
		if strings.Contains(host, ":") {
			return "[" + host + "]"
		}
		return host
	}
	return net.JoinHostPort(host, port)
}

func validatePortText(port string) error {
	if port == "" {
		return errors.New("has an invalid port")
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
