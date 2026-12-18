package resolve

import "fmt"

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
