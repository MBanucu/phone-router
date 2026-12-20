package resolve

import (
	"errors"
	"fmt"
	"strings"
)

// IsTCPCandidateKind reports whether kind is a direct TCP shortcut candidate.
func IsTCPCandidateKind(kind string) bool {
	switch kind {
	case "loopback", "hotspot", "lan", "usb", "overlay":
		return true
	default:
		return false
	}
}

// TCPCandidates returns a copy of the lookup containing only direct TCP
// candidates in their original rank order.
func (l Lookup) TCPCandidates() Lookup {
	filtered := l
	filtered.Candidates = make([]Candidate, 0, len(l.Candidates))
	for _, candidate := range l.Candidates {
		if IsTCPCandidateKind(candidate.Kind) {
			filtered.Candidates = append(filtered.Candidates, candidate)
		}
	}
	return filtered
}

// TCPAddress validates the candidate kind and returns its dialable host:port.
func (c Candidate) TCPAddress() (string, error) {
	if !IsTCPCandidateKind(c.Kind) {
		return "", fmt.Errorf("candidate kind %q is not a TCP candidate", c.Kind)
	}
	return tcpTarget(c.Address)
}

// ParseTCPEndpoint returns the dialable host:port for a tcp://host:port or
// host:port endpoint. HTTP, HTTPS, other schemes and malformed addresses fail.
func ParseTCPEndpoint(endpoint string) (string, error) {
	if endpoint == "" {
		return "", errors.New("TCP endpoint is required")
	}
	if strings.ContainsAny(endpoint, " \t\r\n") {
		return "", errors.New("invalid TCP endpoint address")
	}
	if strings.Contains(endpoint, "://") {
		return endpointTCPTarget(endpoint)
	}
	return tcpTarget(endpoint)
}
