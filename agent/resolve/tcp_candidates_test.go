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
