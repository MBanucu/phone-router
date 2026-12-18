package resolve

import (
	"context"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func probeNow() time.Time {
	return time.Unix(1_800_000_000, 0)
}

func testProber(now *time.Time) *Prober {
	prober := NewProber()
	prober.clock = func() time.Time { return *now }
	return prober
}

func probeCandidate(kind, address string, now time.Time) Candidate {
	return Candidate{Kind: kind, Address: address, TTL: 600000, ExpiresAt: now.Add(10 * time.Minute).UnixMilli()}
}

func deadTCPAddress(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen for dead candidate: %v", err)
	}
	address := listener.Addr().String()
	if err := listener.Close(); err != nil {
		t.Fatalf("close dead candidate listener: %v", err)
	}
	return address
}

func liveTCPAddress(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen for live candidate: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	return listener.Addr().String()
}

func countTCPDials(prober *Prober) *atomic.Int64 {
	var count atomic.Int64
	base := prober.dialContext
	prober.dialContext = func(ctx context.Context, network, address string) (net.Conn, error) {
		count.Add(1)
		return base(ctx, network, address)
	}
	return &count
}

func TestProbeChoosesSecondCandidateWhenFirstIsDown(t *testing.T) {
	now := probeNow()
	dead := deadTCPAddress(t)
	live := liveTCPAddress(t)
	prober := testProber(&now)
	lookup := Lookup{Service: "herdr", Generation: 7, Candidates: []Candidate{
		probeCandidate("lan", dead, now),
		probeCandidate("hotspot", live, now),
	}}

	report := prober.Probe(lookup)

	if report.Chosen == nil {
		t.Fatalf("chosen = nil, want second candidate %s; probes: %+v", live, report.Probes)
	}
	if report.Chosen.Kind != "hotspot" || report.Chosen.Address != live {
		t.Fatalf("chosen = %+v, want hotspot %s", report.Chosen, live)
	}
	if len(report.Probes) != 2 {
		t.Fatalf("probe count = %d, want 2; probes: %+v", len(report.Probes), report.Probes)
	}
	if report.Probes[0].Outcome != ProbeOutcomeFailed || report.Probes[0].Address != dead {
		t.Errorf("first probe = %+v, want failed %s", report.Probes[0], dead)
	}
	if report.Probes[1].Outcome != ProbeOutcomeOK || report.Probes[1].Address != live {
		t.Errorf("second probe = %+v, want ok %s", report.Probes[1], live)
	}
}

func TestProbeHTTPTunnelUsesHeadWithoutBearerAndStopsAtBestCandidate(t *testing.T) {
	now := probeNow()
	var mutex sync.Mutex
	var methods []string
	var authHeaders []string
	failing := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "upstream down", http.StatusServiceUnavailable)
	}))
	defer failing.Close()
	var tunnelHits atomic.Int64
	var redirectTargetHits atomic.Int64
	redirectTarget := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		redirectTargetHits.Add(1)
	}))
	defer redirectTarget.Close()
	reachable := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tunnelHits.Add(1)
		mutex.Lock()
		methods = append(methods, r.Method)
		authHeaders = append(authHeaders, r.Header.Get("Authorization"))
		mutex.Unlock()
		if r.URL.Path == "/redirect" {
			http.Redirect(w, r, redirectTarget.URL, http.StatusFound)
			return
		}
		w.WriteHeader(http.StatusOK)
	}))
	defer reachable.Close()
	prober := testProber(&now)
	lookup := Lookup{Service: "herdr", Generation: 3, Candidates: []Candidate{
		probeCandidate("tunnel", failing.URL, now),
		probeCandidate("tunnel", reachable.URL+"/redirect", now),
		probeCandidate("proxy-fallback", reachable.URL+"/later", now),
	}}

	report := prober.Probe(lookup)

	if report.Chosen == nil || report.Chosen.Address != reachable.URL+"/redirect" {
		t.Fatalf("chosen = %+v, want reachable redirect tunnel; probes: %+v", report.Chosen, report.Probes)
	}
	if len(report.Probes) != 2 {
		t.Fatalf("probe count = %d, want 2 (stop on first reachable); probes: %+v", len(report.Probes), report.Probes)
	}
	if report.Probes[0].Outcome != ProbeOutcomeFailed {
		t.Errorf("first probe = %+v, want failed on HTTP 503", report.Probes[0])
	}
	if report.Probes[1].Outcome != ProbeOutcomeOK {
		t.Errorf("second probe = %+v, want ok on HTTP 302 without following redirect", report.Probes[1])
	}
	if tunnelHits.Load() != 1 {
		t.Errorf("reachable tunnel hits = %d, want 1", tunnelHits.Load())
	}
	if redirectTargetHits.Load() != 0 {
		t.Errorf("redirect target hits = %d, want 0 (redirects disabled)", redirectTargetHits.Load())
	}
	mutex.Lock()
	defer mutex.Unlock()
	if len(methods) != 1 || methods[0] != http.MethodHead {
		t.Errorf("probe methods = %v, want [HEAD]", methods)
	}
	if len(authHeaders) != 1 || authHeaders[0] != "" {
		t.Errorf("probe Authorization headers = %v, want none", authHeaders)
	}
}

func TestProbeNegativeCacheSkipsReprobeWithinTTLAndGenerationChangeInvalidates(t *testing.T) {
	now := probeNow()
	address := deadTCPAddress(t)
	prober := testProber(&now)
	prober.settings.negativeCacheTTL = 30 * time.Second
	dials := countTCPDials(prober)
	lookup := Lookup{Service: "herdr", Generation: 7, Candidates: []Candidate{
		probeCandidate("hotspot", address, now),
	}}

	first := prober.Probe(lookup)
	if first.Chosen != nil || len(first.Probes) != 1 || first.Probes[0].Outcome != ProbeOutcomeFailed {
		t.Fatalf("first probe = %+v, want failed candidate", first)
	}
	if dials.Load() != 1 {
		t.Fatalf("dial count after first probe = %d, want 1", dials.Load())
	}

	now = now.Add(5 * time.Second)
	second := prober.Probe(lookup)
	if second.Chosen != nil || len(second.Probes) != 1 || second.Probes[0].Outcome != ProbeOutcomeCachedFailed {
		t.Fatalf("second probe = %+v, want cached failure", second)
	}
	if dials.Load() != 1 {
		t.Fatalf("dial count after cached probe = %d, want 1", dials.Load())
	}

	now = now.Add(26 * time.Second)
	expired := prober.Probe(lookup)
	if expired.Probes[0].Outcome != ProbeOutcomeFailed {
		t.Fatalf("probe after negative TTL = %+v, want fresh failed probe", expired.Probes[0])
	}
	if dials.Load() != 2 {
		t.Fatalf("dial count after negative TTL = %d, want 2", dials.Load())
	}

	live, err := net.Listen("tcp", address)
	if err != nil {
		t.Fatalf("rebind live candidate listener at %s: %v", address, err)
	}
	defer live.Close()
	now = now.Add(1 * time.Second)
	nextGeneration := lookup
	nextGeneration.Generation = 8
	invalidated := prober.Probe(nextGeneration)
	if invalidated.Chosen == nil || invalidated.Chosen.Address != address {
		t.Fatalf("probe after generation change = %+v, want live candidate chosen", invalidated)
	}
	if len(invalidated.Probes) != 1 || invalidated.Probes[0].Outcome != ProbeOutcomeOK {
		t.Fatalf("probe results after generation change = %+v, want fresh ok probe", invalidated.Probes)
	}
	if dials.Load() != 3 {
		t.Fatalf("dial count after generation change = %d, want 3", dials.Load())
	}
}

func TestProbePositiveCacheSkipsReprobeWithinShortTTLAndExpires(t *testing.T) {
	now := probeNow()
	address := liveTCPAddress(t)
	prober := testProber(&now)
	prober.settings.positiveCacheTTL = 5 * time.Second
	dials := countTCPDials(prober)
	lookup := Lookup{Service: "herdr", Generation: 7, Candidates: []Candidate{
		probeCandidate("lan", address, now),
	}}

	first := prober.Probe(lookup)
	if first.Chosen == nil || first.Probes[0].Outcome != ProbeOutcomeOK {
		t.Fatalf("first probe = %+v, want ok candidate chosen", first)
	}
	now = now.Add(1 * time.Second)
	cached := prober.Probe(lookup)
	if cached.Chosen == nil || cached.Probes[0].Outcome != ProbeOutcomeCachedOK {
		t.Fatalf("cached probe = %+v, want cached-ok chosen", cached)
	}
	if dials.Load() != 1 {
		t.Fatalf("dial count within positive TTL = %d, want 1", dials.Load())
	}
	now = now.Add(5 * time.Second)
	fresh := prober.Probe(lookup)
	if fresh.Chosen == nil || fresh.Probes[0].Outcome != ProbeOutcomeOK {
		t.Fatalf("probe after positive TTL = %+v, want fresh ok probe", fresh)
	}
	if dials.Load() != 2 {
		t.Fatalf("dial count after positive TTL = %d, want 2", dials.Load())
	}
}

func TestProbeNeverProbesEndpointFallbackOrUnknownCandidates(t *testing.T) {
	now := probeNow()
	var fallbackHits atomic.Int64
	fallback := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fallbackHits.Add(1)
		w.WriteHeader(http.StatusOK)
	}))
	defer fallback.Close()
	live := liveTCPAddress(t)
	prober := testProber(&now)
	dials := countTCPDials(prober)
	lookup := Lookup{
		Service:    "herdr",
		Generation: 7,
		Endpoint:   fallback.URL,
		Fallback:   fallback.URL,
		Candidates: []Candidate{probeCandidate("unknown-kind", live, now)},
	}

	report := prober.Probe(lookup)

	if report.Chosen != nil {
		t.Fatalf("chosen = %+v, want none for unsupported candidate kind", report.Chosen)
	}
	if len(report.Probes) != 1 || report.Probes[0].Outcome != ProbeOutcomeFailed {
		t.Fatalf("probes = %+v, want one failed unsupported candidate", report.Probes)
	}
	if dials.Load() != 0 {
		t.Errorf("TCP dial count = %d, want 0 for unsupported candidate kind", dials.Load())
	}
	if fallbackHits.Load() != 0 {
		t.Errorf("endpoint/fallback hits = %d, want 0 (only returned candidates may be probed)", fallbackHits.Load())
	}
}

func TestProbeSkipsExpiredCandidateWithoutDialing(t *testing.T) {
	now := probeNow()
	live := liveTCPAddress(t)
	prober := testProber(&now)
	dials := countTCPDials(prober)
	expired := probeCandidate("lan", live, now)
	expired.ExpiresAt = now.Add(-time.Millisecond).UnixMilli()
	lookup := Lookup{Service: "herdr", Generation: 7, Candidates: []Candidate{expired}}

	report := prober.Probe(lookup)

	if report.Chosen != nil || len(report.Probes) != 1 || report.Probes[0].Outcome != ProbeOutcomeFailed {
		t.Fatalf("report = %+v, want expired candidate failed", report)
	}
	if !strings.Contains(report.Probes[0].Detail, "expired") {
		t.Errorf("detail = %q, want expired reason", report.Probes[0].Detail)
	}
	if dials.Load() != 0 {
		t.Errorf("dial count = %d, want 0 for expired candidate", dials.Load())
	}
}

func TestProbePerCandidateTimeoutFallsBackToNextCandidate(t *testing.T) {
	now := probeNow()
	hanging := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		<-r.Context().Done()
	}))
	defer hanging.Close()
	reachable := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))
	defer reachable.Close()
	prober := testProber(&now)
	prober.settings.perCandidateTimeout = 80 * time.Millisecond
	prober.settings.overallDeadline = 2 * time.Second
	lookup := Lookup{Service: "herdr", Generation: 7, Candidates: []Candidate{
		probeCandidate("tunnel", hanging.URL, now),
		probeCandidate("tunnel", reachable.URL, now),
	}}

	report := prober.Probe(lookup)

	if report.Chosen == nil || report.Chosen.Address != reachable.URL {
		t.Fatalf("chosen = %+v, want second tunnel after timeout; probes: %+v", report.Chosen, report.Probes)
	}
	if len(report.Probes) != 2 || report.Probes[0].Outcome != ProbeOutcomeFailed {
		t.Fatalf("probes = %+v, want timeout failure then ok", report.Probes)
	}
	if report.Probes[0].Detail != "timeout" {
		t.Errorf("timeout detail = %q, want timeout", report.Probes[0].Detail)
	}
}

func TestProbeHonorsOverallDeadline(t *testing.T) {
	now := probeNow()
	hanging := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		<-r.Context().Done()
	}))
	defer hanging.Close()
	prober := testProber(&now)
	prober.settings.perCandidateTimeout = 80 * time.Millisecond
	prober.settings.overallDeadline = 150 * time.Millisecond
	lookup := Lookup{Service: "herdr", Generation: 7, Candidates: []Candidate{
		probeCandidate("tunnel", hanging.URL+"/one", now),
		probeCandidate("tunnel", hanging.URL+"/two", now),
		probeCandidate("tunnel", hanging.URL+"/three", now),
	}}

	started := time.Now()
	report := prober.Probe(lookup)
	elapsed := time.Since(started)

	if report.Chosen != nil {
		t.Fatalf("chosen = %+v, want none before overall deadline", report.Chosen)
	}
	if elapsed > time.Second {
		t.Fatalf("probe elapsed = %s, want bounded by overall deadline", elapsed)
	}
	if len(report.Probes) == 0 || len(report.Probes) > 3 {
		t.Fatalf("probe count = %d, want 1..3", len(report.Probes))
	}
	for _, result := range report.Probes {
		if result.Outcome != ProbeOutcomeFailed {
			t.Errorf("probe result = %+v, want failed", result)
		}
	}
}
