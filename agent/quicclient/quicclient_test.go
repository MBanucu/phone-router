package quicclient

import (
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/resolve"
)

func TestNegativeMemory(t *testing.T) {
	now := time.Now()
	m := NewNegativeMemory(time.Minute)
	key := TransportKey{Service: "demo.dir", Generation: 1, Address: "127.0.0.1:443"}
	if m.IsBlocked(key) {
		t.Fatal("unexpected blocked")
	}
	m.MarkFailure(key, now.Add(10*time.Second))
	if !m.IsBlocked(key) {
		t.Fatal("expected blocked")
	}
	m.Clear()
	if m.IsBlocked(key) {
		t.Fatal("expected cleared")
	}
}

func TestModeAllowsQUIC(t *testing.T) {
	if ok, err := ModeAllowsQUIC(ModeOff, false); err != nil || ok {
		t.Fatalf("off: %v %v", ok, err)
	}
	if ok, err := ModeAllowsQUIC(ModeAuto, true); err != nil || ok {
		t.Fatalf("auto proxy: %v %v", ok, err)
	}
	if ok, err := ModeAllowsQUIC("bogus", false); err == nil || ok {
		t.Fatalf("bogus: %v %v", ok, err)
	}
	if ok, err := ModeAllowsQUIC(ModeRequire, true); err == nil || ok {
		t.Fatalf("require proxy should fail, got %v %v", ok, err)
	}
}

func TestQUICAddressAndCandidates(t *testing.T) {
	candidate := resolve.Candidate{Kind: "tunnel", Address: "quic://Demo.Dir:8443/path"}
	if !isQUICCandidate(candidate) {
		t.Fatal("expected quic candidate")
	}
	addr, err := QUICAddress(candidate)
	if err != nil || addr != "demo.dir:8443" {
		t.Fatalf("addr=%q err=%v", addr, err)
	}
	lookup := resolve.Lookup{Candidates: []resolve.Candidate{
		{Kind: "tunnel", Address: "https://example.com"},
		{Kind: "loopback", Address: "quic://[::1]:9443"},
	}}
	found, ok := FirstQUICCandidate(lookup)
	if !ok || found.Address != "quic://[::1]:9443" {
		t.Fatalf("first quic candidate wrong: %+v", found)
	}
	addr, err = quicAddress("quic://example.com")
	if err != nil || addr != "example.com:443" {
		t.Fatalf("default port addr=%q err=%v", addr, err)
	}
}
