// Package egressproxy dials TCP targets through an opt-in HTTP CONNECT proxy.
package egressproxy

import (
	"bufio"
	"context"
	"crypto/tls"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const (
	// Redacted replaces proxy credentials in rendered configuration.
	Redacted = "[REDACTED]"

	defaultDialTimeout      = 10 * time.Second
	maxConnectHeaderLine    = 4096
	maxConnectHeaderBytes   = 32 * 1024
	maxConnectHeaderLines   = 100
	defaultProxyPortHTTPS   = "443"
	defaultProxyPortHTTP    = "80"
	defaultFallbackDelay    = 250 * time.Millisecond
	maxAuthChallengeBytes   = 128
	basicAuthPrefix         = "Basic "
	connectMethod           = "CONNECT"
	proxyAuthorizationKey   = "Proxy-Authorization"
	proxyHTTPResponsePrefix = "HTTP/"
)

// Dialer opens TCP connections directly or through one HTTP CONNECT proxy.
type Dialer struct {
	proxyAddress string
	proxyTLS     bool
	proxyHost    string
	authHeader   string
	timeout      time.Duration
	noProxy      []noProxyRule
}

// Normalize validates a proxy URL and returns its canonical form.
func Normalize(raw string) (string, error) {
	parsed, err := parseProxyURL(raw)
	if err != nil {
		return "", err
	}
	parsed.Scheme = strings.ToLower(parsed.Scheme)
	hostname := strings.ToLower(parsed.Hostname())
	if ip := net.ParseIP(hostname); ip != nil {
		hostname = ip.String()
	}
	port := parsed.Port()
	host := hostname
	if strings.Contains(hostname, ":") {
		host = "[" + hostname + "]"
	}
	if port != "" {
		host = net.JoinHostPort(hostname, port)
	}
	parsed.Host = host
	parsed.Path = ""
	parsed.RawPath = ""
	return parsed.String(), nil
}

// Redact returns a proxy URL with userinfo removed so credentials never render.
func Redact(raw string) string {
	if raw == "" {
		return ""
	}
	parsed, err := url.Parse(raw)
	if err != nil || parsed.Scheme == "" || parsed.Host == "" {
		return Redacted
	}
	if parsed.User == nil {
		return raw
	}
	parsed.User = nil
	return parsed.Scheme + "://" + Redacted + "@" + parsed.Host
}

// NewDialer builds a fail-closed HTTP CONNECT dialer for one proxy URL.
func NewDialer(rawURL, noProxy string, timeout time.Duration) (*Dialer, error) {
	normalized, err := Normalize(rawURL)
	if err != nil {
		return nil, err
	}
	parsed, err := url.Parse(normalized)
	if err != nil {
		return nil, errors.New("egress proxy URL is invalid")
	}
	if timeout <= 0 {
		timeout = defaultDialTimeout
	}
	port := parsed.Port()
	if port == "" {
		if strings.EqualFold(parsed.Scheme, "https") {
			port = defaultProxyPortHTTPS
		} else {
			port = defaultProxyPortHTTP
		}
	}
	dialer := &Dialer{
		proxyAddress: net.JoinHostPort(strings.ToLower(parsed.Hostname()), port),
		proxyTLS:     strings.EqualFold(parsed.Scheme, "https"),
		proxyHost:    strings.ToLower(parsed.Hostname()),
		timeout:      timeout,
		noProxy:      parseNoProxy(noProxy),
	}
	if parsed.User != nil {
		username := parsed.User.Username()
		password, _ := parsed.User.Password()
		credentials := base64.StdEncoding.EncodeToString([]byte(username + ":" + password))
		dialer.authHeader = basicAuthPrefix + credentials
	}
	return dialer, nil
}

func parseProxyURL(raw string) (*url.URL, error) {
	if raw == "" {
		return nil, errors.New("egressProxy is required")
	}
	for index := 0; index < len(raw); index++ {
		character := raw[index]
		if character <= 0x20 || character >= 0x7f {
			return nil, errors.New("egressProxy must not contain whitespace or control characters")
		}
	}
	parsed, err := url.Parse(raw)
	if err != nil {
		return nil, errors.New("egressProxy must be a valid URL")
	}
	scheme := strings.ToLower(parsed.Scheme)
	if scheme != "http" && scheme != "https" {
		return nil, errors.New("egressProxy must use http or https")
	}
	if parsed.Opaque != "" || parsed.Host == "" || parsed.Hostname() == "" {
		return nil, errors.New("egressProxy must include a proxy host")
	}
	if parsed.Path != "" && parsed.Path != "/" || parsed.RawQuery != "" || parsed.Fragment != "" {
		return nil, errors.New("egressProxy must be an origin without path, query or fragment")
	}
	port := parsed.Port()
	if port != "" {
		value, err := strconv.Atoi(port)
		if err != nil || value < 1 || value > 65535 {
			return nil, errors.New("egressProxy has an invalid port")
		}
	}
	if strings.HasSuffix(parsed.Host, ":") {
		return nil, errors.New("egressProxy has an empty port")
	}
	if parsed.User != nil {
		if err := validateCredential(parsed.User.Username()); err != nil {
			return nil, err
		}
		if password, present := parsed.User.Password(); present {
			if err := validateCredential(password); err != nil {
				return nil, err
			}
		}
	}
	return parsed, nil
}

func validateCredential(value string) error {
	for index := 0; index < len(value); index++ {
		character := value[index]
		if character < 0x20 || character == 0x7f {
			return errors.New("egressProxy credentials must not contain control characters")
		}
	}
	return nil
}

// DialContext opens a TCP tunnel to address, or dials directly when NO_PROXY matches.
func (d *Dialer) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	if ctx == nil {
		return nil, errors.New("context must not be nil")
	}
	if network != "tcp" && network != "tcp4" && network != "tcp6" {
		return nil, errors.New("egress proxy supports TCP only")
	}
	target, err := validateTarget(address)
	if err != nil {
		return nil, err
	}
	direct := &net.Dialer{Timeout: d.timeout, FallbackDelay: defaultFallbackDelay}
	if d.bypasses(target) {
		return direct.DialContext(ctx, network, target)
	}
	return d.dialProxy(ctx, target)
}

func validateTarget(address string) (string, error) {
	if address == "" || strings.TrimSpace(address) != address {
		return "", errors.New("egress target address is invalid")
	}
	host, port, err := net.SplitHostPort(address)
	if err != nil || host == "" || port == "" {
		return "", errors.New("egress target must be host:port")
	}
	for index := 0; index < len(host); index++ {
		character := host[index]
		if character <= 0x20 || character >= 0x7f ||
			strings.ContainsRune("/\\@?#", rune(character)) {
			return "", errors.New("egress target host is invalid")
		}
	}
	value, err := strconv.Atoi(port)
	if err != nil || value < 1 || value > 65535 {
		return "", errors.New("egress target port is invalid")
	}
	return net.JoinHostPort(host, port), nil
}

func (d *Dialer) dialProxy(ctx context.Context, target string) (net.Conn, error) {
	dialer := &net.Dialer{Timeout: d.timeout, FallbackDelay: defaultFallbackDelay}
	connection, err := dialer.DialContext(ctx, "tcp", d.proxyAddress)
	if err != nil {
		return nil, fmt.Errorf("egress proxy dial: %w", err)
	}
	ok := false
	defer func() {
		if !ok {
			connection.Close()
		}
	}()
	deadline := time.Now().Add(d.timeout)
	if contextDeadline, present := ctx.Deadline(); present && contextDeadline.Before(deadline) {
		deadline = contextDeadline
	}
	if err := connection.SetDeadline(deadline); err != nil {
		return nil, fmt.Errorf("egress proxy deadline: %w", err)
	}
	stop := context.AfterFunc(ctx, func() { connection.SetDeadline(time.Now()) })
	defer stop()
	proxyConnection := connection
	if d.proxyTLS {
		tlsConnection := tls.Client(connection, &tls.Config{
			MinVersion: tls.VersionTLS12,
			ServerName: d.proxyHost,
		})
		if err := tlsConnection.HandshakeContext(ctx); err != nil {
			return nil, fmt.Errorf("egress proxy TLS handshake: %w", err)
		}
		proxyConnection = tlsConnection
	}
	if err := writeConnectRequest(proxyConnection, target, d.authHeader); err != nil {
		return nil, err
	}
	reader := bufio.NewReader(proxyConnection)
	response, err := readConnectResponse(reader)
	if err != nil {
		return nil, err
	}
	if response.status == 407 {
		if response.authChallenge != "" {
			return nil, fmt.Errorf(
				"egress proxy CONNECT failed with HTTP %d (proxy authentication required: %s)",
				response.status,
				response.authChallenge)
		}
		return nil, fmt.Errorf(
			"egress proxy CONNECT failed with HTTP %d (proxy authentication required)",
			response.status)
	}
	if response.status < 200 || response.status > 299 {
		return nil, fmt.Errorf("egress proxy CONNECT failed with HTTP %d", response.status)
	}
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if !stop() {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
	}
	if err := proxyConnection.SetDeadline(time.Time{}); err != nil {
		return nil, fmt.Errorf("egress proxy clear deadline: %w", err)
	}
	ok = true
	return &bufferedConn{Conn: proxyConnection, reader: reader}, nil
}

func writeConnectRequest(writer io.Writer, target, authHeader string) error {
	var request strings.Builder
	request.WriteString(connectMethod)
	request.WriteString(" ")
	request.WriteString(target)
	request.WriteString(" HTTP/1.1\r\nHost: ")
	request.WriteString(target)
	request.WriteString("\r\n")
	if authHeader != "" {
		request.WriteString(proxyAuthorizationKey)
		request.WriteString(": ")
		request.WriteString(authHeader)
		request.WriteString("\r\n")
	}
	request.WriteString("\r\n")
	if _, err := io.WriteString(writer, request.String()); err != nil {
		return errors.New("egress proxy CONNECT send failed")
	}
	return nil
}

type connectResponse struct {
	status        int
	authChallenge string
}

func readConnectResponse(reader *bufio.Reader) (connectResponse, error) {
	line, err := readLimitedHeaderLine(reader)
	if err != nil {
		return connectResponse{}, errors.New("egress proxy CONNECT response is malformed")
	}
	fields := strings.Fields(line)
	if len(fields) < 2 || !strings.HasPrefix(fields[0], proxyHTTPResponsePrefix) || len(fields[1]) != 3 {
		return connectResponse{}, errors.New("egress proxy CONNECT response is malformed")
	}
	status, err := strconv.Atoi(fields[1])
	if err != nil || status < 100 || status > 599 {
		return connectResponse{}, errors.New("egress proxy CONNECT response is malformed")
	}
	result := connectResponse{status: status}
	total := len(line)
	for lines := 0; ; lines++ {
		if lines >= maxConnectHeaderLines {
			return connectResponse{}, errors.New("egress proxy response headers are too large")
		}
		header, err := readLimitedHeaderLine(reader)
		if err != nil {
			return connectResponse{}, errors.New("egress proxy CONNECT response is malformed")
		}
		total += len(header)
		if total > maxConnectHeaderBytes {
			return connectResponse{}, errors.New("egress proxy response headers are too large")
		}
		trimmed := strings.TrimRight(header, "\r\n")
		if trimmed == "" {
			return result, nil
		}
		if name, value, found := strings.Cut(trimmed, ":"); found &&
			strings.EqualFold(strings.TrimSpace(name), "Proxy-Authenticate") &&
			result.authChallenge == "" {
			result.authChallenge = sanitizeAuthChallenge(strings.TrimSpace(value))
		}
	}
}

func sanitizeAuthChallenge(raw string) string {
	var builder strings.Builder
	for _, character := range raw {
		if character < 0x20 || character == 0x7f {
			character = ' '
		}
		if builder.Len() >= maxAuthChallengeBytes {
			break
		}
		builder.WriteRune(character)
	}
	return strings.TrimSpace(builder.String())
}

func readLimitedHeaderLine(reader *bufio.Reader) (string, error) {
	buffer := make([]byte, 0, 128)
	for {
		fragment, err := reader.ReadSlice('\n')
		if len(buffer)+len(fragment) > maxConnectHeaderLine {
			return "", errors.New("egress proxy response header line is too large")
		}
		buffer = append(buffer, fragment...)
		if err == nil {
			return string(buffer), nil
		}
		if errors.Is(err, bufio.ErrBufferFull) {
			continue
		}
		return "", err
	}
}

type bufferedConn struct {
	net.Conn
	reader *bufio.Reader
}

func (c *bufferedConn) Read(buffer []byte) (int, error) {
	return c.reader.Read(buffer)
}

func (c *bufferedConn) CloseWrite() error {
	if closeWriter, ok := c.Conn.(interface{ CloseWrite() error }); ok {
		return closeWriter.CloseWrite()
	}
	return nil
}

func (c *bufferedConn) CloseRead() error {
	if closeReader, ok := c.Conn.(interface{ CloseRead() error }); ok {
		return closeReader.CloseRead()
	}
	return nil
}

type noProxyRule struct {
	all  bool
	host string
	port string
	ip   net.IP
	cidr *net.IPNet
}

func parseNoProxy(raw string) []noProxyRule {
	var rules []noProxyRule
	for _, entry := range strings.Split(raw, ",") {
		entry = strings.TrimSpace(entry)
		if entry == "" {
			continue
		}
		if entry == "*" {
			rules = append(rules, noProxyRule{all: true})
			continue
		}
		if _, network, err := net.ParseCIDR(strings.Trim(entry, "[]")); err == nil {
			rules = append(rules, noProxyRule{cidr: network})
			continue
		}
		host, port := splitNoProxyEntry(entry)
		host = strings.TrimSuffix(strings.ToLower(host), ".")
		host = strings.TrimPrefix(host, ".")
		host = strings.TrimPrefix(host, "*.")
		if host == "" {
			continue
		}
		rule := noProxyRule{host: host, port: port}
		if ip := net.ParseIP(host); ip != nil {
			rule.ip = ip
		}
		rules = append(rules, rule)
	}
	return rules
}

func splitNoProxyEntry(entry string) (string, string) {
	if strings.HasPrefix(entry, "[") {
		if end := strings.Index(entry, "]"); end > 0 {
			host := entry[1:end]
			rest := entry[end+1:]
			if strings.HasPrefix(rest, ":") {
				return host, rest[1:]
			}
			return host, ""
		}
	}
	if strings.Count(entry, ":") == 1 {
		host, port, _ := strings.Cut(entry, ":")
		if host != "" && port != "" {
			return host, port
		}
	}
	return entry, ""
}

func (d *Dialer) bypasses(address string) bool {
	host, port, err := net.SplitHostPort(address)
	if err != nil {
		return false
	}
	host = strings.TrimSuffix(strings.ToLower(host), ".")
	ip := net.ParseIP(host)
	if host == "localhost" || strings.HasSuffix(host, ".localhost") ||
		ip != nil && ip.IsLoopback() {
		return true
	}
	for _, rule := range d.noProxy {
		if rule.all {
			return true
		}
		if rule.port != "" && rule.port != port {
			continue
		}
		if rule.cidr != nil {
			if ip != nil && rule.cidr.Contains(ip) {
				return true
			}
			continue
		}
		if rule.ip != nil {
			if ip != nil && rule.ip.Equal(ip) {
				return true
			}
			continue
		}
		if host == rule.host || strings.HasSuffix(host, "."+rule.host) {
			return true
		}
	}
	return false
}
