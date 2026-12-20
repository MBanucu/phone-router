package resolve

import (
	"testing"
)

func TestLookupTCPCandidatesKeepsOnlyDirectTCPKindsInOrder(t *testing.T) {
	lookup := Lookup{
		Service:    "herdr",
		Generation: 7,
		Candidates: []Candidate{
			{Kind: "tunnel", Address: "https://tunnel.example.test"},
			{Kind: "lan", Address: "http://192.168.1.20:22"},
			{Kind: "proxy-fallback", Address: "https://fallback.example.test"},
			{Kind: "hotspot", Address: "10.0.0.2:22"},
			{Kind: "usb", Address: "192.168.42.129:22"},
		},
	}

	filtered := lookup.TCPCandidates()

	if filtered.Service != "herdr" || filtered.Generation != 7 {
		t.Fatalf("filtered metadata = %+v, want service and generation preserved", filtered)
	}
	if len(filtered.Candidates) != 3 {
		t.Fatalf("candidates = %+v, want 3 TCP candidates", filtered.Candidates)
	}
	for index, kind := range []string{"lan", "hotspot", "usb"} {
		if filtered.Candidates[index].Kind != kind {
			t.Errorf("candidates[%d].Kind = %q, want %q", index, filtered.Candidates[index].Kind, kind)
		}
	}
	if len(lookup.Candidates) != 5 {
		t.Errorf("original lookup candidates mutated: %+v", lookup.Candidates)
	}
}

func TestCandidateTCPAddressRejectsNonTCPKind(t *testing.T) {
	_, err := Candidate{Kind: "tunnel", Address: "https://tunnel.example.test"}.TCPAddress()

	if err == nil {
		t.Fatal("TCPAddress accepted a tunnel candidate, want error")
	}
}

func TestParseTCPEndpointAcceptsTCPURLAndHostPort(t *testing.T) {
	cases := map[string]string{
		"tcp://192.0.2.10:2222":  "192.0.2.10:2222",
		"tcp://[2001:db8::1]:22": "[2001:db8::1]:22",
		"192.0.2.10:2222":        "192.0.2.10:2222",
		"[2001:db8::1]:22":       "[2001:db8::1]:22",
	}
	for endpoint, want := range cases {
		got, err := ParseTCPEndpoint(endpoint)
		if err != nil {
			t.Errorf("ParseTCPEndpoint(%q) error = %v", endpoint, err)
			continue
		}
		if got != want {
			t.Errorf("ParseTCPEndpoint(%q) = %q, want %q", endpoint, got, want)
		}
	}
}

func TestParseTCPEndpointRejectsHTTPAndMalformedAddresses(t *testing.T) {
	for _, endpoint := range []string{
		"",
		"http://192.0.2.10:80",
		"https://tunnel.example.test",
		"udp://192.0.2.10:53",
		"tcp://192.0.2.10",
		"tcp://user@192.0.2.10:22",
		"tcp://192.0.2.10:22/path",
		"192.0.2.10",
		"192.0.2.10:0",
	} {
		if got, err := ParseTCPEndpoint(endpoint); err == nil {
			t.Errorf("ParseTCPEndpoint(%q) = %q, want error", endpoint, got)
		}
	}
}
