package resolve

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func probedLookup(service, endpoint string, generation int64, now time.Time) Lookup {
	return Lookup{
		Service:    service,
		Provider:   "cloudflare-quick",
		Endpoint:   endpoint,
		Generation: generation,
		IssuedAt:   now.UnixMilli(),
		ExpiresAt:  now.Add(time.Minute).UnixMilli(),
		Health:     "healthy",
		Candidates: []Candidate{},
	}
}

func TestProbeEndpointHTTPHeadFailsOnServerErrorWithoutBearer(t *testing.T) {
	var mutex sync.Mutex
	var methods []string
	var authHeaders []string
	reachable := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		mutex.Lock()
		methods = append(methods, request.Method)
		authHeaders = append(authHeaders, request.Header.Get("Authorization"))
		mutex.Unlock()
		writer.WriteHeader(http.StatusNoContent)
	}))
	defer reachable.Close()
	failing := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		http.Error(writer, "upstream down", http.StatusServiceUnavailable)
	}))
	defer failing.Close()
	prober := NewProber()

	if err := prober.ProbeEndpoint(context.Background(), reachable.URL); err != nil {
		t.Fatalf("ProbeEndpoint live = %v, want nil", err)
	}
	if err := prober.ProbeEndpoint(context.Background(), failing.URL); err == nil {
		t.Fatal("ProbeEndpoint 503 = nil, want failure")
	}
	closed := deadTCPAddress(t)
	if err := prober.ProbeEndpoint(context.Background(), "http://"+closed); err == nil {
		t.Fatal("ProbeEndpoint connection refused = nil, want failure")
	}
	mutex.Lock()
	defer mutex.Unlock()
	if len(methods) != 1 || methods[0] != http.MethodHead {
		t.Fatalf("probe methods = %v, want one HEAD", methods)
	}
	if len(authHeaders) != 1 || authHeaders[0] != "" {
		t.Fatalf("probe Authorization = %v, want empty", authHeaders)
	}
}

func TestProbeEndpointTCPConnectAndRejectUnsupportedScheme(t *testing.T) {
	prober := NewProber()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen live TCP endpoint: %v", err)
	}
	address := listener.Addr().String()
	if err := prober.ProbeEndpoint(context.Background(), "tcp://"+address); err != nil {
		t.Fatalf("ProbeEndpoint live TCP = %v, want nil", err)
	}
	if err := prober.ProbeEndpoint(context.Background(), address); err != nil {
		t.Fatalf("ProbeEndpoint host:port = %v, want nil", err)
	}
	if err := listener.Close(); err != nil {
		t.Fatalf("close live TCP endpoint: %v", err)
	}
	if err := prober.ProbeEndpoint(context.Background(), "tcp://"+address); err == nil {
		t.Fatal("ProbeEndpoint closed TCP = nil, want failure")
	}
	for _, endpoint := range []string{
		"ftp://example.test/file",
		"https://user:secret@example.test",
		"tcp://example.test",
		"http://example.test/ path",
	} {
		if err := prober.ProbeEndpoint(context.Background(), endpoint); err == nil {
			t.Errorf("ProbeEndpoint(%q) = nil, want rejection", endpoint)
		}
	}
}

func TestProbeEndpointRejectsRedirectTargetAsUnreached(t *testing.T) {
	var targetHits atomic.Int64
	target := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		targetHits.Add(1)
		writer.WriteHeader(http.StatusOK)
	}))
	defer target.Close()
	redirecting := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		http.Redirect(writer, request, target.URL, http.StatusFound)
	}))
	defer redirecting.Close()
	prober := NewProber()

	if err := prober.ProbeEndpoint(context.Background(), redirecting.URL); err != nil {
		t.Fatalf("ProbeEndpoint redirect = %v, want status-only acceptance", err)
	}
	if targetHits.Load() != 0 {
		t.Fatalf("redirect target hits = %d, want 0 (no redirect following)", targetHits.Load())
	}
}

func TestLeaseResolverRepeatsDirectoryLookupAfterFailedEndpointProbe(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	var sourceCalls atomic.Int64
	var mutex sync.Mutex
	var probes []string
	lookups := []Lookup{
		probedLookup("herdr", "https://first.example.test", 1, now),
		probedLookup("herdr", "https://second.example.test", 2, now),
	}
	resolver, err := NewLeaseResolver(
		LeaseSourceFunc(func(_ context.Context, service string) (Lookup, error) {
			index := int(sourceCalls.Add(1)) - 1
			if index >= len(lookups) {
				t.Fatalf("unexpected lookup call %d", index+1)
			}
			return lookups[index], nil
		}),
		func(_ context.Context, endpoint string) error {
			mutex.Lock()
			probes = append(probes, endpoint)
			mutex.Unlock()
			if endpoint == "https://first.example.test" {
				return errors.New("HTTP 503")
			}
			return nil
		},
		LeaseResolverOptions{Now: func() time.Time { return now }},
	)
	if err != nil {
		t.Fatalf("NewLeaseResolver: %v", err)
	}

	lookup, err := resolver.LookupContext(context.Background(), "herdr")
	if err != nil {
		t.Fatalf("LookupContext: %v", err)
	}
	if lookup.Generation != 2 || lookup.Endpoint != "https://second.example.test" {
		t.Fatalf("lookup = %+v, want second generation 2", lookup)
	}
	if sourceCalls.Load() != 2 {
		t.Fatalf("source calls = %d, want 2 after failed probe", sourceCalls.Load())
	}
	mutex.Lock()
	defer mutex.Unlock()
	if len(probes) != 2 || probes[0] != "https://first.example.test" ||
		probes[1] != "https://second.example.test" {
		t.Fatalf("probes = %v, want failed then accepted endpoint", probes)
	}
}

func TestLeaseResolverFailsClosedAfterBoundedProbeFailures(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	var sourceCalls atomic.Int64
	var probeCalls atomic.Int64
	resolver, err := NewLeaseResolver(
		LeaseSourceFunc(func(_ context.Context, service string) (Lookup, error) {
			sourceCalls.Add(1)
			return probedLookup(service, "https://dead.example.test", 1, now), nil
		}),
		func(_ context.Context, endpoint string) error {
			probeCalls.Add(1)
			return errors.New("probe failed")
		},
		LeaseResolverOptions{Attempts: 3, Now: func() time.Time { return now }},
	)
	if err != nil {
		t.Fatalf("NewLeaseResolver: %v", err)
	}

	lookup, err := resolver.LookupContext(context.Background(), "herdr")
	if !errors.Is(err, ErrProbeFailed) {
		t.Fatalf("LookupContext error = %v, want ErrProbeFailed", err)
	}
	if lookup.Service != "" || lookup.Endpoint != "" {
		t.Fatalf("failed lookup = %+v, want discarded zero value", lookup)
	}
	if sourceCalls.Load() != 3 || probeCalls.Load() != 3 {
		t.Fatalf("calls source=%d probe=%d, want 3 and 3", sourceCalls.Load(), probeCalls.Load())
	}
}

func TestLeaseResolverDoesNotRetryMalformedOrExpiredLookup(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	cases := []struct {
		name    string
		lookup  Lookup
		wantErr error
	}{
		{
			name:    "service mismatch",
			lookup:  probedLookup("other", "https://endpoint.example.test", 1, now),
			wantErr: nil,
		},
		{
			name: "expired",
			lookup: func() Lookup {
				expired := probedLookup("herdr", "https://endpoint.example.test", 1, now)
				expired.ExpiresAt = now.UnixMilli()
				return expired
			}(),
			wantErr: ErrNotFound,
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			var sourceCalls atomic.Int64
			var probeCalls atomic.Int64
			resolver, err := NewLeaseResolver(
				LeaseSourceFunc(func(_ context.Context, _ string) (Lookup, error) {
					sourceCalls.Add(1)
					return tc.lookup, nil
				}),
				func(_ context.Context, _ string) error {
					probeCalls.Add(1)
					return nil
				},
				LeaseResolverOptions{Attempts: 3, Now: func() time.Time { return now }},
			)
			if err != nil {
				t.Fatalf("NewLeaseResolver: %v", err)
			}
			_, err = resolver.LookupContext(context.Background(), "herdr")
			if err == nil {
				t.Fatal("LookupContext = nil, want rejection")
			}
			if tc.wantErr != nil && !errors.Is(err, tc.wantErr) {
				t.Fatalf("LookupContext error = %v, want %v", err, tc.wantErr)
			}
			if sourceCalls.Load() != 1 {
				t.Fatalf("source calls = %d, want 1 (no retry for invalid lookup)", sourceCalls.Load())
			}
			if probeCalls.Load() != 0 {
				t.Fatalf("probe calls = %d, want 0 for invalid lookup", probeCalls.Load())
			}
		})
	}
}

func TestLeaseResolverProbeTimeoutCancelsSlowProbeAndRepeats(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	var probeCalls atomic.Int64
	resolver, err := NewLeaseResolver(
		LeaseSourceFunc(func(_ context.Context, service string) (Lookup, error) {
			return probedLookup(service, "https://slow.example.test", 1, now), nil
		}),
		func(ctx context.Context, _ string) error {
			probeCalls.Add(1)
			<-ctx.Done()
			return ctx.Err()
		},
		LeaseResolverOptions{
			Attempts:     2,
			ProbeTimeout: 20 * time.Millisecond,
			Now:          func() time.Time { return now },
		},
	)
	if err != nil {
		t.Fatalf("NewLeaseResolver: %v", err)
	}
	started := time.Now()
	_, err = resolver.LookupContext(context.Background(), "herdr")
	if !errors.Is(err, ErrProbeFailed) {
		t.Fatalf("LookupContext error = %v, want ErrProbeFailed", err)
	}
	if probeCalls.Load() != 2 {
		t.Fatalf("probe calls = %d, want 2 bounded attempts", probeCalls.Load())
	}
	if elapsed := time.Since(started); elapsed > time.Second {
		t.Fatalf("slow probe attempts took %s, want bounded timeout", elapsed)
	}
}

func TestNewLeaseResolverValidatesDependenciesFailClosed(t *testing.T) {
	source := LeaseSourceFunc(func(context.Context, string) (Lookup, error) {
		return Lookup{}, nil
	})
	probe := func(context.Context, string) error { return nil }
	cases := []struct {
		name   string
		source LeaseSource
		probe  ProbeFunc
		opts   LeaseResolverOptions
	}{
		{name: "missing source", probe: probe},
		{name: "missing probe", source: source},
		{name: "negative attempts", source: source, probe: probe, opts: LeaseResolverOptions{Attempts: -1}},
		{name: "negative probe timeout", source: source, probe: probe, opts: LeaseResolverOptions{ProbeTimeout: -time.Second}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if _, err := NewLeaseResolver(tc.source, tc.probe, tc.opts); err == nil {
				t.Fatal("NewLeaseResolver accepted invalid configuration")
			}
		})
	}
}

func TestLeaseResolverProbesEveryLookupSoDeadLeaseIsNotMasked(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	var probeCalls atomic.Int64
	probeHealthy := true
	resolver, err := NewLeaseResolver(
		LeaseSourceFunc(func(_ context.Context, service string) (Lookup, error) {
			return probedLookup(service, "https://lease.example.test", 7, now), nil
		}),
		func(context.Context, string) error {
			probeCalls.Add(1)
			if !probeHealthy {
				return errors.New("probe failed")
			}
			return nil
		},
		LeaseResolverOptions{Now: func() time.Time { return now }, Attempts: 1},
	)
	if err != nil {
		t.Fatalf("NewLeaseResolver: %v", err)
	}
	if _, err := resolver.LookupContext(context.Background(), "herdr"); err != nil {
		t.Fatalf("first LookupContext: %v", err)
	}
	probeHealthy = false
	_, err = resolver.LookupContext(context.Background(), "herdr")
	if !errors.Is(err, ErrProbeFailed) {
		t.Fatalf("second LookupContext error = %v, want ErrProbeFailed for dead lease", err)
	}
	if probeCalls.Load() != 2 {
		t.Fatalf("probe calls = %d, want 2 (no probe cache masking a dead lease)", probeCalls.Load())
	}
}

func TestLeaseResolverDefaultBudgetFitsDNSClientTimeout(t *testing.T) {
	if DefaultEndpointProbeTimeout > 5*time.Second {
		t.Fatalf("default lease probe timeout = %s, want at most 5s total budget", DefaultEndpointProbeTimeout)
	}
	if DefaultLeaseAttempts < 2 {
		t.Fatalf("DefaultLeaseAttempts = %d, want at least 2 adaptive attempts", DefaultLeaseAttempts)
	}
}

func TestLeaseResolverSlowProbeUsesRemainingBudgetWithoutEqualSplit(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	var probeCalls atomic.Int64
	resolver, err := NewLeaseResolver(
		LeaseSourceFunc(func(_ context.Context, service string) (Lookup, error) {
			return probedLookup(service, "https://slow.example.test", 1, now), nil
		}),
		func(ctx context.Context, _ string) error {
			probeCalls.Add(1)
			select {
			case <-time.After(200 * time.Millisecond):
				return nil
			case <-ctx.Done():
				return ctx.Err()
			}
		},
		LeaseResolverOptions{
			Attempts:     2,
			ProbeTimeout: 5 * time.Second,
			Now:          func() time.Time { return now },
		},
	)
	if err != nil {
		t.Fatalf("NewLeaseResolver: %v", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 350*time.Millisecond)
	defer cancel()
	if _, err := resolver.LookupContext(ctx, "herdr"); err != nil {
		t.Fatalf("LookupContext slow probe within budget = %v, want nil", err)
	}
	if probeCalls.Load() != 1 {
		t.Fatalf("probe calls = %d, want 1 (slow attempt gets the remaining budget)", probeCalls.Load())
	}
}

func TestLeaseResolverAdaptsProbeTimeoutToContextBudget(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	var mutex sync.Mutex
	var budgets []time.Duration
	resolver, err := NewLeaseResolver(
		LeaseSourceFunc(func(_ context.Context, service string) (Lookup, error) {
			return probedLookup(service, "https://lease.example.test", 1, now), nil
		}),
		func(ctx context.Context, _ string) error {
			if deadline, ok := ctx.Deadline(); ok {
				mutex.Lock()
				budgets = append(budgets, time.Until(deadline))
				mutex.Unlock()
			}
			<-ctx.Done()
			return ctx.Err()
		},
		LeaseResolverOptions{
			Attempts:     2,
			ProbeTimeout: 100 * time.Millisecond,
			Now:          func() time.Time { return now },
		},
	)
	if err != nil {
		t.Fatalf("NewLeaseResolver: %v", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 120*time.Millisecond)
	defer cancel()
	started := time.Now()
	_, err = resolver.LookupContext(ctx, "herdr")
	if err == nil {
		t.Fatal("LookupContext = nil, want probe failure")
	}
	if elapsed := time.Since(started); elapsed > 160*time.Millisecond {
		t.Fatalf("lookup elapsed = %s, want bounded by context budget", elapsed)
	}
	mutex.Lock()
	defer mutex.Unlock()
	if len(budgets) != 2 {
		t.Fatalf("probe calls = %d, want 2", len(budgets))
	}
	if budgets[0] < 80*time.Millisecond {
		t.Fatalf("first probe budget = %s, want full per-attempt budget near 100ms (not equal-split)", budgets[0])
	}
	if budgets[1] > 40*time.Millisecond {
		t.Fatalf("second probe budget = %s, want remaining budget after first timeout", budgets[1])
	}
}
