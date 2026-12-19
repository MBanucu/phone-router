package resolve

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

const (
	// DefaultLeaseAttempts bounds directory re-requests after failed endpoint probes.
	DefaultLeaseAttempts = 3
	// DefaultEndpointProbeTimeout bounds one endpoint lease probe attempt
	// (CONNECT/TLS plus HEAD for proxy-only deployments).
	DefaultEndpointProbeTimeout = 4 * time.Second
)

// ErrProbeFailed reports that every fetched endpoint lease failed its direct probe.
var ErrProbeFailed = errors.New("lease probe failed")

// ProbeFunc checks one endpoint lease address through its public path.
type ProbeFunc func(ctx context.Context, endpoint string) error

// LeaseSource fetches the directory lookup for one service.
type LeaseSource interface {
	LookupContext(ctx context.Context, service string) (Lookup, error)
}

// LeaseSourceFunc adapts a lookup function to LeaseSource.
type LeaseSourceFunc func(ctx context.Context, service string) (Lookup, error)

// LookupContext calls f.
func (f LeaseSourceFunc) LookupContext(ctx context.Context, service string) (Lookup, error) {
	return f(ctx, service)
}

// LeaseResolverOptions tunes lease endpoint probing and failure repeat.
type LeaseResolverOptions struct {
	Attempts     int
	ProbeTimeout time.Duration
	Now          func() time.Time
}

// LeaseResolver accepts a directory lookup only after its endpoint lease
// passes a direct probe, repeating the directory request on probe failure.
type LeaseResolver struct {
	source       LeaseSource
	probe        ProbeFunc
	attempts     int
	probeTimeout time.Duration
	now          func() time.Time
	mutex        sync.Mutex
	probeCache   map[leaseProbeCacheKey]time.Time
}

type leaseProbeCacheKey struct {
	service    string
	endpoint   string
	generation int64
}

// NewLeaseResolver validates dependencies and builds a probing lease resolver.
func NewLeaseResolver(
	source LeaseSource, probe ProbeFunc, opts LeaseResolverOptions) (*LeaseResolver, error) {
	if source == nil {
		return nil, errors.New("lease source is required")
	}
	if probe == nil {
		return nil, errors.New("lease probe is required")
	}
	attempts := opts.Attempts
	if attempts == 0 {
		attempts = DefaultLeaseAttempts
	}
	if attempts < 0 {
		return nil, errors.New("lease attempts must be positive")
	}
	probeTimeout := opts.ProbeTimeout
	if probeTimeout == 0 {
		probeTimeout = DefaultEndpointProbeTimeout
	}
	if probeTimeout < 0 {
		return nil, errors.New("lease probe timeout must be positive")
	}
	now := opts.Now
	if now == nil {
		now = time.Now
	}
	return &LeaseResolver{
		source:       source,
		probe:        probe,
		attempts:     attempts,
		probeTimeout: probeTimeout,
		now:          now,
		probeCache:   make(map[leaseProbeCacheKey]time.Time),
	}, nil
}

// LookupContext fetches and validates a directory lookup, probes its endpoint
// lease, and repeats the lookup on probe failure up to the bounded attempts.
// Failed candidates are discarded and never returned.
func (r *LeaseResolver) LookupContext(ctx context.Context, service string) (Lookup, error) {
	if ctx == nil {
		return Lookup{}, errors.New("context must not be nil")
	}
	if err := config.ValidateServiceName(service); err != nil {
		return Lookup{}, fmt.Errorf("invalid service: %w", err)
	}
	var lastProbe error
	for attempt := 1; attempt <= r.attempts; attempt++ {
		if err := ctx.Err(); err != nil {
			return Lookup{}, err
		}
		lookup, err := r.source.LookupContext(ctx, service)
		if err != nil {
			return Lookup{}, err
		}
		if err := lookup.Validate(service); err != nil {
			return Lookup{}, fmt.Errorf("invalid directory lookup: %w", err)
		}
		now := r.now()
		if lookup.ExpiresAt <= now.UnixMilli() {
			return Lookup{}, fmt.Errorf("%w: lookup expired", ErrNotFound)
		}
		if r.probeCached(service, lookup, now) {
			return lookup, nil
		}
		timeout := r.adaptiveTimeout(ctx, r.attempts-attempt+1)
		probeContext, cancel := context.WithTimeout(ctx, timeout)
		err = r.probe(probeContext, lookup.Endpoint)
		cancel()
		if err == nil {
			r.storeProbeCache(service, lookup, r.now())
			return lookup, nil
		}
		lastProbe = err
	}
	return Lookup{}, fmt.Errorf(
		"%w: %s failed after %d attempts: %s",
		ErrProbeFailed,
		service,
		r.attempts,
		boundedDetail(lastProbe.Error()))
}

func (r *LeaseResolver) adaptiveTimeout(ctx context.Context, attemptsLeft int) time.Duration {
	timeout := r.probeTimeout
	if attemptsLeft < 1 {
		attemptsLeft = 1
	}
	if deadline, present := ctx.Deadline(); present {
		remaining := time.Until(deadline)
		if remaining <= 0 {
			return 0
		}
		share := remaining / time.Duration(attemptsLeft)
		if share < timeout {
			timeout = share
		}
	}
	return timeout
}

func (r *LeaseResolver) probeCached(service string, lookup Lookup, now time.Time) bool {
	key := leaseProbeCacheKey{
		service:    service,
		endpoint:   lookup.Endpoint,
		generation: lookup.Generation,
	}
	r.mutex.Lock()
	defer r.mutex.Unlock()
	expiresAt, found := r.probeCache[key]
	if !found {
		return false
	}
	if !now.Before(expiresAt) {
		delete(r.probeCache, key)
		return false
	}
	return true
}

func (r *LeaseResolver) storeProbeCache(service string, lookup Lookup, now time.Time) {
	ttl := DefaultPositiveCacheTTL
	if ttl <= 0 {
		return
	}
	expiresAt := now.Add(ttl)
	if candidateExpiry := time.UnixMilli(lookup.ExpiresAt); candidateExpiry.Before(expiresAt) {
		expiresAt = candidateExpiry
	}
	if !expiresAt.After(now) {
		return
	}
	key := leaseProbeCacheKey{
		service:    service,
		endpoint:   lookup.Endpoint,
		generation: lookup.Generation,
	}
	r.mutex.Lock()
	defer r.mutex.Unlock()
	for existingKey, existingExpiry := range r.probeCache {
		if !now.Before(existingExpiry) {
			delete(r.probeCache, existingKey)
		}
	}
	if _, exists := r.probeCache[key]; !exists && len(r.probeCache) >= maxProbeCacheItems {
		for existingKey := range r.probeCache {
			delete(r.probeCache, existingKey)
			break
		}
	}
	r.probeCache[key] = expiresAt
}
