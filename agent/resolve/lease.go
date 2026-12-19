package resolve

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

const (
	// DefaultLeaseAttempts bounds directory re-requests after failed endpoint probes.
	DefaultLeaseAttempts = 3
	// DefaultEndpointProbeTimeout bounds one endpoint lease probe attempt
	// and the total probe budget when the caller sets no deadline. Each
	// attempt may use the remaining budget (capped here) so a slow
	// CONNECT/TLS/HEAD attempt is not cut short by an equal split; fast
	// failures still retry within the same bounded budget.
	DefaultEndpointProbeTimeout = 5 * time.Second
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
	budgetContext, cancelBudget := context.WithTimeout(ctx, DefaultEndpointProbeTimeout)
	defer cancelBudget()
	ctx = budgetContext
	var lastProbe error
	for attempt := 1; attempt <= r.attempts; attempt++ {
		if err := ctx.Err(); err != nil {
			if lastProbe != nil {
				break
			}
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
		timeout := r.remainingBudget(ctx)
		if timeout <= 0 {
			break
		}
		probeContext, cancel := context.WithTimeout(ctx, timeout)
		err = r.probe(probeContext, lookup.Endpoint)
		cancel()
		if err == nil {
			return lookup, nil
		}
		lastProbe = err
	}
	if lastProbe == nil {
		if err := ctx.Err(); err != nil {
			return Lookup{}, err
		}
		lastProbe = errors.New("probe budget exhausted")
	}
	return Lookup{}, fmt.Errorf(
		"%w: %s failed after %d attempts: %s",
		ErrProbeFailed,
		service,
		r.attempts,
		boundedDetail(lastProbe.Error()))
}

func (r *LeaseResolver) remainingBudget(ctx context.Context) time.Duration {
	timeout := r.probeTimeout
	if deadline, present := ctx.Deadline(); present {
		remaining := time.Until(deadline)
		if remaining < timeout {
			timeout = remaining
		}
	}
	return timeout
}
