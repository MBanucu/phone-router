package localproxy

import (
	"bytes"
	"errors"
	"fmt"
	"io"
	"net"
	"net/url"
	"strings"
	"time"
)

const (
	protocolTLS  = "tls"
	protocolHTTP = "http"

	maxTLSRecordBytes    = 1 << 14
	maxClientHelloBytes  = 64 << 10
	maxHTTPHeadBytes     = 32 << 10
	maxInboundSniffBytes = 64 << 10
)

type sniffResult struct {
	host     string
	protocol string
	prefix   []byte
}

func sniffConnection(conn net.Conn, timeout time.Duration) (sniffResult, error) {
	if err := conn.SetReadDeadline(time.Now().Add(timeout)); err != nil {
		return sniffResult{}, fmt.Errorf("set sniff deadline: %w", err)
	}
	buffer := make([]byte, 0, 2048)
	chunk := make([]byte, 4096)
	for len(buffer) < maxInboundSniffBytes {
		count, err := conn.Read(chunk)
		if count > 0 {
			if len(buffer)+count > maxInboundSniffBytes {
				return sniffResult{}, errors.New("inbound request exceeds maximum sniff size")
			}
			buffer = append(buffer, chunk[:count]...)
			result, done, parseErr := parseSniff(buffer)
			if parseErr != nil {
				return sniffResult{}, parseErr
			}
			if done {
				if clearErr := conn.SetReadDeadline(time.Time{}); clearErr != nil {
					return sniffResult{}, fmt.Errorf("clear sniff deadline: %w", clearErr)
				}
				result.prefix = append([]byte(nil), buffer...)
				return result, nil
			}
		}
		if err != nil {
			if errors.Is(err, io.EOF) {
				return sniffResult{}, errors.New("connection closed before SNI or Host header")
			}
			return sniffResult{}, fmt.Errorf("read SNI or Host header: %w", err)
		}
	}
	return sniffResult{}, errors.New("inbound request exceeds maximum sniff size")
}

func parseSniff(data []byte) (sniffResult, bool, error) {
	if len(data) == 0 {
		return sniffResult{}, false, nil
	}
	switch {
	case data[0] == 0x16:
		host, done, err := parseTLSClientHello(data)
		if err != nil || !done {
			return sniffResult{}, done, err
		}
		return sniffResult{host: host, protocol: protocolTLS}, true, nil
	case isHTTPMethodStart(data[0]):
		host, done, err := parseHTTPHost(data)
		if err != nil || !done {
			return sniffResult{}, done, err
		}
		return sniffResult{host: host, protocol: protocolHTTP}, true, nil
	default:
		return sniffResult{}, true, errors.New("connection is neither TLS nor HTTP")
	}
}

func isHTTPMethodStart(character byte) bool {
	return character >= 'A' && character <= 'Z'
}

func parseTLSClientHello(data []byte) (string, bool, error) {
	offset := 0
	handshake := make([]byte, 0, 512)
	for offset < len(data) {
		if len(data)-offset < 5 {
			return "", false, nil
		}
		contentType := data[offset]
		versionMajor := data[offset+1]
		versionMinor := data[offset+2]
		length := int(data[offset+3])<<8 | int(data[offset+4])
		if contentType != 0x16 {
			return "", true, errors.New("TLS record is not a handshake record")
		}
		if versionMajor != 0x03 || versionMinor > 0x04 {
			return "", true, errors.New("TLS record version is invalid")
		}
		if length == 0 || length > maxTLSRecordBytes {
			return "", true, errors.New("TLS record length is invalid")
		}
		if offset+5+length > len(data) {
			return "", false, nil
		}
		handshake = append(handshake, data[offset+5:offset+5+length]...)
		offset += 5 + length
		if len(handshake) >= 4 {
			if handshake[0] != 0x01 {
				return "", true, errors.New("TLS handshake is not a ClientHello")
			}
			bodyLength := int(handshake[1])<<16 | int(handshake[2])<<8 | int(handshake[3])
			if bodyLength == 0 || bodyLength > maxClientHelloBytes {
				return "", true, errors.New("TLS ClientHello length is invalid")
			}
			if len(handshake) >= 4+bodyLength {
				host, err := parseClientHelloBody(handshake[4 : 4+bodyLength])
				if err != nil {
					return "", true, err
				}
				return host, true, nil
			}
		}
	}
	return "", false, nil
}

func parseClientHelloBody(body []byte) (string, error) {
	position := 0
	if len(body) < 34 {
		return "", errors.New("TLS ClientHello is truncated")
	}
	position += 2 + 32
	sessionLength, next, err := readUint8(body, position)
	if err != nil {
		return "", err
	}
	position = next + int(sessionLength)
	if position > len(body) {
		return "", errors.New("TLS ClientHello session id is truncated")
	}
	cipherLength, next, err := readUint16(body, position)
	if err != nil {
		return "", err
	}
	if cipherLength < 2 || cipherLength%2 != 0 {
		return "", errors.New("TLS ClientHello cipher suites are invalid")
	}
	position = next + int(cipherLength)
	if position > len(body) {
		return "", errors.New("TLS ClientHello cipher suites are truncated")
	}
	compressionLength, next, err := readUint8(body, position)
	if err != nil {
		return "", err
	}
	if compressionLength == 0 {
		return "", errors.New("TLS ClientHello compression methods are missing")
	}
	position = next + int(compressionLength)
	if position > len(body) {
		return "", errors.New("TLS ClientHello compression methods are truncated")
	}
	if position == len(body) {
		return "", errors.New("TLS ClientHello has no SNI extension")
	}
	extensionsLength, next, err := readUint16(body, position)
	if err != nil {
		return "", err
	}
	position = next
	if position+int(extensionsLength) != len(body) {
		return "", errors.New("TLS ClientHello extensions length is invalid")
	}
	end := position + int(extensionsLength)
	host := ""
	for position < end {
		if end-position < 4 {
			return "", errors.New("TLS extension header is truncated")
		}
		extensionType := int(body[position])<<8 | int(body[position+1])
		extensionLength := int(body[position+2])<<8 | int(body[position+3])
		position += 4
		if position+extensionLength > end {
			return "", errors.New("TLS extension payload is truncated")
		}
		if extensionType == 0 {
			if host != "" {
				return "", errors.New("TLS ClientHello has duplicate SNI extensions")
			}
			host, err = parseServerNameExtension(body[position : position+extensionLength])
			if err != nil {
				return "", err
			}
		}
		position += extensionLength
	}
	if host == "" {
		return "", errors.New("TLS ClientHello has no SNI host name")
	}
	return host, nil
}

func parseServerNameExtension(data []byte) (string, error) {
	listLength, position, err := readUint16(data, 0)
	if err != nil {
		return "", err
	}
	if position+int(listLength) != len(data) {
		return "", errors.New("TLS SNI list length is invalid")
	}
	end := position + int(listLength)
	host := ""
	for position < end {
		if end-position < 3 {
			return "", errors.New("TLS SNI entry is truncated")
		}
		nameType := data[position]
		nameLength := int(data[position+1])<<8 | int(data[position+2])
		position += 3
		if nameLength == 0 || position+nameLength > end {
			return "", errors.New("TLS SNI host name length is invalid")
		}
		if nameType != 0 {
			return "", errors.New("TLS SNI entry is not a host name")
		}
		if host != "" {
			return "", errors.New("TLS SNI contains multiple host names")
		}
		host, err = normalizeHostname(string(data[position : position+nameLength]))
		if err != nil {
			return "", fmt.Errorf("TLS SNI host name: %w", err)
		}
		position += nameLength
	}
	if host == "" {
		return "", errors.New("TLS SNI extension is empty")
	}
	return host, nil
}

func readUint8(data []byte, position int) (byte, int, error) {
	if position < 0 || position >= len(data) {
		return 0, position, errors.New("TLS ClientHello is truncated")
	}
	return data[position], position + 1, nil
}

func readUint16(data []byte, position int) (uint16, int, error) {
	if position < 0 || position+2 > len(data) {
		return 0, position, errors.New("TLS ClientHello is truncated")
	}
	return uint16(data[position])<<8 | uint16(data[position+1]), position + 2, nil
}

func parseHTTPHost(data []byte) (string, bool, error) {
	terminator := bytes.Index(data, []byte("\r\n\r\n"))
	if terminator < 0 {
		if len(data) > maxHTTPHeadBytes {
			return "", true, errors.New("HTTP request head exceeds maximum size")
		}
		return "", false, nil
	}
	if terminator+4 > maxHTTPHeadBytes {
		return "", true, errors.New("HTTP request head exceeds maximum size")
	}
	lines := strings.Split(string(data[:terminator]), "\r\n")
	if len(lines) == 0 {
		return "", true, errors.New("HTTP request line is missing")
	}
	requestLine, err := parseHTTPRequestLine(lines[0])
	if err != nil {
		return "", true, err
	}
	host := ""
	hostCount := 0
	for _, line := range lines[1:] {
		name, value, err := parseHTTPHeaderLine(line)
		if err != nil {
			return "", true, err
		}
		if !strings.EqualFold(name, "Host") {
			continue
		}
		hostCount++
		if hostCount > 1 {
			return "", true, errors.New("HTTP request has duplicate Host headers")
		}
		host, err = normalizeHostHeader(value)
		if err != nil {
			return "", true, err
		}
	}
	if requestLine.absoluteHost != "" {
		if host != "" && host != requestLine.absoluteHost {
			return "", true, errors.New("HTTP Host header does not match absolute-form request target")
		}
		if host == "" {
			host = requestLine.absoluteHost
		}
	}
	if host == "" {
		return "", true, errors.New("HTTP request is missing a Host header")
	}
	return host, true, nil
}

type parsedHTTPRequestLine struct {
	method       string
	target       string
	version      string
	absoluteHost string
}

func parseHTTPRequestLine(line string) (parsedHTTPRequestLine, error) {
	parts := strings.Split(line, " ")
	if len(parts) != 3 || parts[0] == "" || parts[1] == "" || parts[2] == "" {
		return parsedHTTPRequestLine{}, errors.New("HTTP request line is malformed")
	}
	if !isToken(parts[0]) || parts[0] == "CONNECT" {
		return parsedHTTPRequestLine{}, errors.New("HTTP method is not allowed")
	}
	if parts[2] != "HTTP/1.1" && parts[2] != "HTTP/1.0" {
		return parsedHTTPRequestLine{}, errors.New("HTTP version is not supported")
	}
	target, absoluteHost, err := parseHTTPRequestTarget(parts[1])
	if err != nil {
		return parsedHTTPRequestLine{}, err
	}
	return parsedHTTPRequestLine{
		method:       parts[0],
		target:       target,
		version:      parts[2],
		absoluteHost: absoluteHost,
	}, nil
}

func parseHTTPRequestTarget(raw string) (string, string, error) {
	if strings.HasPrefix(raw, "/") {
		if strings.HasPrefix(raw, "//") {
			return "", "", errors.New("HTTP request target must be an origin-form path")
		}
		if err := validateOriginTarget(raw); err != nil {
			return "", "", err
		}
		return raw, "", nil
	}
	lower := strings.ToLower(raw)
	if !strings.HasPrefix(lower, "http://") && !strings.HasPrefix(lower, "https://") {
		return "", "", errors.New("HTTP request target must be an origin-form path or absolute URL")
	}
	for index := 0; index < len(raw); index++ {
		if raw[index] <= 0x20 || raw[index] == 0x7f {
			return "", "", errors.New("HTTP request target contains control characters")
		}
	}
	parsed, err := url.Parse(raw)
	if err != nil || parsed.User != nil || parsed.Host == "" || parsed.Hostname() == "" ||
		parsed.Fragment != "" {
		return "", "", errors.New("HTTP absolute-form request target is invalid")
	}
	host, err := normalizeHostHeader(parsed.Host)
	if err != nil {
		return "", "", err
	}
	target := parsed.EscapedPath()
	if target == "" {
		target = "/"
	}
	if parsed.RawQuery != "" {
		target += "?" + parsed.RawQuery
	}
	if err := validateOriginTarget(target); err != nil {
		return "", "", err
	}
	return target, host, nil
}

func validateOriginTarget(target string) error {
	if !strings.HasPrefix(target, "/") || strings.HasPrefix(target, "//") {
		return errors.New("HTTP request target must be an origin-form path")
	}
	for index := 0; index < len(target); index++ {
		if target[index] <= 0x20 || target[index] == 0x7f {
			return errors.New("HTTP request target contains control characters")
		}
	}
	return nil
}

func prepareHTTPRequest(prefix []byte, endpointAuthority string) ([]byte, error) {
	if endpointAuthority != "" && strings.ContainsAny(endpointAuthority, "\r\n") {
		return nil, errors.New("HTTP endpoint authority is invalid")
	}
	terminator := bytes.Index(prefix, []byte("\r\n\r\n"))
	if terminator < 0 {
		return nil, errors.New("HTTP request head is incomplete")
	}
	lines := bytes.Split(prefix[:terminator], []byte("\r\n"))
	requestLine, err := parseHTTPRequestLine(string(lines[0]))
	if err != nil {
		return nil, err
	}
	lines[0] = []byte(requestLine.method + " " + requestLine.target + " " + requestLine.version)
	hostIndex := -1
	for index := 1; index < len(lines); index++ {
		separator := bytes.IndexByte(lines[index], ':')
		if separator <= 0 {
			continue
		}
		if !strings.EqualFold(string(lines[index][:separator]), "Host") {
			continue
		}
		if hostIndex >= 0 {
			return nil, errors.New("HTTP request has duplicate Host headers")
		}
		hostIndex = index
	}
	if endpointAuthority != "" {
		if hostIndex >= 0 {
			lines[hostIndex] = []byte("Host: " + endpointAuthority)
		} else {
			lines = append(lines, nil)
			copy(lines[2:], lines[1:])
			lines[1] = []byte("Host: " + endpointAuthority)
		}
	}
	rewritten := bytes.Join(lines, []byte("\r\n"))
	result := make([]byte, 0, len(rewritten)+len(prefix)-terminator)
	result = append(result, rewritten...)
	result = append(result, prefix[terminator:]...)
	return result, nil
}

func parseHTTPHeaderLine(line string) (string, string, error) {
	if line == "" {
		return "", "", errors.New("HTTP header line is empty")
	}
	if line[0] == ' ' || line[0] == '\t' {
		return "", "", errors.New("HTTP header folding is not allowed")
	}
	separator := strings.IndexByte(line, ':')
	if separator <= 0 {
		return "", "", errors.New("HTTP header is malformed")
	}
	name := line[:separator]
	if !isToken(name) {
		return "", "", errors.New("HTTP header name is invalid")
	}
	value := strings.TrimSpace(line[separator+1:])
	for index := 0; index < len(value); index++ {
		if value[index] < 0x20 && value[index] != '\t' || value[index] == 0x7f {
			return "", "", errors.New("HTTP header value contains control characters")
		}
	}
	return name, value, nil
}

func isToken(value string) bool {
	if value == "" {
		return false
	}
	for index := 0; index < len(value); index++ {
		character := value[index]
		if character >= 'a' && character <= 'z' ||
			character >= 'A' && character <= 'Z' ||
			character >= '0' && character <= '9' {
			continue
		}
		switch character {
		case '!', '#', '$', '%', '&', '\'', '*', '+', '-', '.', '^', '_', '`', '|', '~':
			continue
		default:
			return false
		}
	}
	return true
}
