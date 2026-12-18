package tunnel

import (
	"regexp"
	"strconv"
	"strings"
)

const urlBoundaryCharacters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._~:/?#[]@!$&'()*+,;=%-"

var (
	tryCloudflarePattern = regexp.MustCompile(
		`https://([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)\.trycloudflare\.com`)
	hostURLPattern = regexp.MustCompile(
		`https?://([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)`)
	pinggyPattern = regexp.MustCompile(
		`(https?|tcp)://([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)(?::([0-9]+))?`)
	tailscaleHTTPPattern = regexp.MustCompile(
		`(?i)(https?)://([A-Za-z0-9.-]+\.ts\.net)(?::([0-9]{1,5}))?`)
	tailscaleTCPPattern = regexp.MustCompile(
		`(?i)tcp://([A-Za-z0-9.-]+\.ts\.net):([0-9]{1,5})`)
	zrokPattern = regexp.MustCompile(
		`(?i)https://([A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.share\.zrok\.io)`)
)

var pinggyDomains = []string{
	"pinggy.io", "pinggy.link", "pinggy.net", "pinggy-free.link", "pinggy.online",
}

var pinggyServiceHosts = map[string]bool{
	"pinggy.io":           true,
	"www.pinggy.io":       true,
	"a.pinggy.io":         true,
	"free.pinggy.io":      true,
	"pro.pinggy.io":       true,
	"dashboard.pinggy.io": true,
}

var localhostRunDomains = []string{"lhr.life", "localhost.run"}

var localhostRunServiceHosts = map[string]bool{
	"localhost.run":       true,
	"www.localhost.run":   true,
	"admin.localhost.run": true,
	"docs.localhost.run":  true,
	"lhr.life":            true,
	"www.lhr.life":        true,
}

var serveoDomains = []string{"serveo.net", "serveousercontent.com"}

var serveoServiceHosts = map[string]bool{
	"serveo.net":            true,
	"www.serveo.net":        true,
	"console.serveo.net":    true,
	"status.serveo.net":     true,
	"serveousercontent.com": true,
}

// ParseEndpoint extracts the first provider-valid public endpoint from one line
// of tunnel output using the same host and boundary rules as the Java runners.
func ParseEndpoint(provider, line string) (string, bool) {
	if strings.ContainsRune(line, 0) {
		return "", false
	}
	switch provider {
	case "cloudflare-quick":
		return parseTryCloudflare(line)
	case "pinggy":
		return parsePinggy(line)
	case "localhost-run":
		return parseHostURL(line, localhostRunDomains, localhostRunServiceHosts)
	case "serveo":
		return parseHostURL(line, serveoDomains, serveoServiceHosts)
	case "tailscale-serve":
		return parseTailscale(line)
	case "zrok":
		return parseZrok(line)
	default:
		return "", false
	}
}

func parseTryCloudflare(line string) (string, bool) {
	for _, match := range tryCloudflarePattern.FindAllStringSubmatchIndex(line, -1) {
		if !validTokenBoundaries(line, match[0], match[1]) {
			continue
		}
		return line[match[0]:match[1]], true
	}
	return "", false
}

func parseHostURL(line string, domains []string, serviceHosts map[string]bool) (string, bool) {
	for _, match := range hostURLPattern.FindAllStringSubmatchIndex(line, -1) {
		if !validTokenBoundaries(line, match[0], match[1]) {
			continue
		}
		host := strings.ToLower(line[match[2]:match[3]])
		if !isPublicDomainHost(host, domains, serviceHosts) {
			continue
		}
		return "https://" + host, true
	}
	return "", false
}

func parsePinggy(line string) (string, bool) {
	for _, match := range pinggyPattern.FindAllStringSubmatchIndex(line, -1) {
		scheme := line[match[2]:match[3]]
		host := strings.ToLower(line[match[4]:match[5]])
		if !isPublicDomainHost(host, pinggyDomains, pinggyServiceHosts) {
			continue
		}
		if scheme == "tcp" {
			if match[6] < 0 || match[7] < 0 {
				continue
			}
			port, ok := parseBoundedPort(line[match[6]:match[7]])
			if !ok {
				continue
			}
			return "tcp://" + host + ":" + strconv.Itoa(port), true
		}
		return "https://" + host, true
	}
	return "", false
}

func parseTailscale(line string) (string, bool) {
	for _, match := range tailscaleTCPPattern.FindAllStringSubmatchIndex(line, -1) {
		if !validTokenBoundaries(line, match[0], match[1]) {
			continue
		}
		host := strings.ToLower(line[match[2]:match[3]])
		if !isTailnetHost(host) {
			continue
		}
		port, ok := parseBoundedPort(line[match[4]:match[5]])
		if !ok {
			continue
		}
		return "tcp://" + host + ":" + strconv.Itoa(port), true
	}
	for _, match := range tailscaleHTTPPattern.FindAllStringSubmatchIndex(line, -1) {
		if !validTokenBoundaries(line, match[0], match[1]) {
			continue
		}
		scheme := strings.ToLower(line[match[2]:match[3]])
		host := strings.ToLower(line[match[4]:match[5]])
		if !isTailnetHost(host) {
			continue
		}
		if match[6] < 0 || match[7] < 0 {
			return scheme + "://" + host, true
		}
		portText := line[match[6]:match[7]]
		if _, ok := parseBoundedPort(portText); !ok {
			continue
		}
		return scheme + "://" + host + ":" + portText, true
	}
	return "", false
}

func parseZrok(line string) (string, bool) {
	for _, match := range zrokPattern.FindAllStringSubmatchIndex(line, -1) {
		if !validTokenBoundaries(line, match[0], match[1]) {
			continue
		}
		host := strings.ToLower(line[match[2]:match[3]])
		return "https://" + host, true
	}
	return "", false
}

func validTokenBoundaries(line string, start, end int) bool {
	if start > 0 && strings.ContainsRune(urlBoundaryCharacters, rune(line[start-1])) {
		return false
	}
	if end < len(line) {
		next := line[end]
		alphanumeric := next >= 'A' && next <= 'Z' ||
			next >= 'a' && next <= 'z' ||
			next >= '0' && next <= '9'
		if alphanumeric || next == '.' || next == ':' || next == '-' {
			return false
		}
	}
	return true
}

func isPublicDomainHost(host string, domains []string, serviceHosts map[string]bool) bool {
	if serviceHosts[host] {
		return false
	}
	for _, domain := range domains {
		if strings.HasSuffix(host, "."+domain) {
			return true
		}
	}
	return false
}

func isTailnetHost(host string) bool {
	if !strings.HasSuffix(host, ".ts.net") {
		return false
	}
	labels := strings.Split(host, ".")
	if len(labels) < 4 {
		return false
	}
	for _, label := range labels {
		if label == "" {
			return false
		}
	}
	return true
}

func parseBoundedPort(digits string) (int, bool) {
	if digits == "" || len(digits) > 5 {
		return 0, false
	}
	port, err := strconv.Atoi(digits)
	if err != nil || port < 1 || port > 65535 {
		return 0, false
	}
	return port, true
}
