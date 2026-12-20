package sshproxy

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"net"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const (
	endpointKind    = "endpoint"
	sshBannerPrefix = "SSH-2.0-"

	// DefaultBannerTimeout bounds the optional SSH identification banner read.
	DefaultBannerTimeout = 250 * time.Millisecond
)

// ErrStaleGeneration reports a repeated lookup whose generation went backwards.
var ErrStaleGeneration = errors.New("stale directory generation")

// Resolver fetches, validates and probes TCP targets for one SSH connection.
type Resolver struct {
	source              resolve.LeaseSource
	attempts            int
	budget              time.Duration
	perCandidateTimeout time.Duration
	probeDeadline       time.Duration
	bannerTimeout       time.Duration
	clock               func() time.Time
	dialContext         func(ctx context.Context, network, address string) (net.Conn, error)
}

// NewResolver builds a resolver with the shared lookup, probe and repeat bounds.
func NewResolver(source resolve.LeaseSource) (*Resolver, error) {
	if source == nil {
		return nil, errors.New("lookup source is required")
	}
	dialer := &net.Dialer{}
	return &Resolver{
		source:              source,
		attempts:            resolve.DefaultLeaseAttempts,
		budget:              resolve.DefaultEndpointProbeTimeout,
		perCandidateTimeout: resolve.DefaultPerCandidateTimeout,
		probeDeadline:       resolve.DefaultOverallDeadline,
		bannerTimeout:       DefaultBannerTimeout,
		clock:               time.Now,
		dialContext:         dialer.DialContext,
	}, nil
}

// TCPTargets keeps direct TCP candidates in rank order, removes HTTP or HTTPS
// entries, adds a valid TCP endpoint and deduplicates repeated addresses.
func TCPTargets(lookup resolve.Lookup) []Target {
	targets := make([]Target, 0, len(lookup.Candidates)+1)
	seen := make(map[string]bool, len(lookup.Candidates)+1)
	for _, candidate := range lookup.Candidates {
		if !resolve.IsTCPCandidateKind(candidate.Kind) {
			continue
		}
		address, err := resolve.ParseTCPEndpoint(candidate.Address)
		if err != nil || seen[address] {
			continue
		}
		seen[address] = true
		targets = append(targets, Target{
			Kind:      candidate.Kind,
			Address:   address,
			ExpiresAt: candidate.ExpiresAt,
		})
	}
	address, err := resolve.ParseTCPEndpoint(lookup.Endpoint)
	if err == nil && !seen[address] {
		targets = append(targets, Target{
			Kind:      endpointKind,
			Address:   address,
			ExpiresAt: lookup.ExpiresAt,
		})
	}
	return targets
}

// Resolve fetches a fresh lookup, validates expiry and generation, probes TCP
// targets before any client bytes and repeats the lookup on failed probes.
func (r *Resolver) Resolve(ctx context.Context, service string) (Target, error) {
	if ctx == nil {
		return Target{}, errors.New("context must not be nil")
	}
	if err := config.ValidateServiceName(service); err != nil {
		return Target{}, fmt.Errorf("invalid service: %w", err)
	}
	budgetContext, cancelBudget := context.WithTimeout(ctx, r.budget)
	defer cancelBudget()
	highestGeneration := int64(-1)
	lastProbe := "no probe attempted"
	for attempt := 1; attempt <= r.attempts; attempt++ {
		if budgetContext.Err() != nil {
			break
		}
		lookup, err := r.fetchLookup(budgetContext, service, highestGeneration)
		if err != nil {
			return Target{}, err
		}
		highestGeneration = lookup.Generation
		targets := TCPTargets(lookup)
		if len(targets) == 0 {
			return Target{}, fmt.Errorf("%w: no TCP candidate for %s", resolve.ErrUnreachable, service)
		}
		chosen, detail := r.probeTargets(budgetContext, targets)
		if chosen != nil {
			return *chosen, nil
		}
		lastProbe = detail
	}
	if err := ctx.Err(); err != nil {
		return Target{}, err
	}
	return Target{}, fmt.Errorf(
		"%w: no reachable TCP candidate for %s after %d attempts: %s",
		resolve.ErrUnreachable,
		service,
		r.attempts,
		lastProbe)
}

func (r *Resolver) fetchLookup(
	ctx context.Context,
	service string,
	highestGeneration int64,
) (resolve.Lookup, error) {
	lookup, err := r.source.LookupContext(ctx, service)
	if err != nil {
		return resolve.Lookup{}, err
	}
	if err := lookup.Validate(service); err != nil {
		return resolve.Lookup{}, fmt.Errorf("invalid directory lookup: %w", err)
	}
	if lookup.ExpiresAt <= r.clock().UnixMilli() {
		return resolve.Lookup{}, fmt.Errorf("%w: lookup expired", resolve.ErrNotFound)
	}
	if lookup.Generation < highestGeneration {
		return resolve.Lookup{}, fmt.Errorf(
			"%w: generation %d is below %d",
			ErrStaleGeneration,
			lookup.Generation,
			highestGeneration)
	}
	return lookup, nil
}

func (r *Resolver) probeTargets(ctx context.Context, targets []Target) (*Target, string) {
	probeContext, cancel := context.WithTimeout(ctx, r.probeDeadline)
	defer cancel()
	lastDetail := "no TCP target probed"
	for _, target := range targets {
		if target.ExpiresAt <= 0 || target.ExpiresAt <= r.clock().UnixMilli() {
			lastDetail = "candidate expired"
			continue
		}
		if probeContext.Err() != nil {
			lastDetail = "probe deadline exceeded"
			break
		}
		timeout := r.probeTimeout(probeContext)
		if timeout <= 0 {
			lastDetail = "probe deadline exceeded"
			break
		}
		candidateContext, cancelCandidate := context.WithTimeout(probeContext, timeout)
		err := r.probeTarget(candidateContext, target)
		cancelCandidate()
		if err == nil {
			chosen := target
			return &chosen, ""
		}
		lastDetail = err.Error()
	}
	return nil, lastDetail
}

func (r *Resolver) probeTimeout(ctx context.Context) time.Duration {
	timeout := r.perCandidateTimeout
	if deadline, present := ctx.Deadline(); present {
		if remaining := time.Until(deadline); remaining < timeout {
			timeout = remaining
		}
	}
	return timeout
}

func (r *Resolver) probeTarget(ctx context.Context, target Target) error {
	connection, err := r.dialContext(ctx, "tcp", target.Address)
	if err != nil {
		return fmt.Errorf("dial %s: %w", target.Address, err)
	}
	defer connection.Close()
	return readSSHBanner(connection, bannerDeadline(ctx, r.bannerTimeout))
}

func bannerDeadline(ctx context.Context, timeout time.Duration) time.Time {
	deadline := time.Now().Add(timeout)
	if contextDeadline, present := ctx.Deadline(); present && contextDeadline.Before(deadline) {
		return contextDeadline
	}
	return deadline
}

func readSSHBanner(connection net.Conn, deadline time.Time) error {
	if err := connection.SetReadDeadline(deadline); err != nil {
		return fmt.Errorf("set banner read deadline: %w", err)
	}
	prefixLength := len(sshBannerPrefix)
	banner := make([]byte, 0, prefixLength)
	buffer := make([]byte, prefixLength)
	for len(banner) < prefixLength {
		read, err := connection.Read(buffer[:prefixLength-len(banner)])
		if read > 0 {
			banner = append(banner, buffer[:read]...)
			if len(banner) >= prefixLength {
				break
			}
		}
		if err != nil {
			if len(banner) == 0 {
				// The banner read is optional, so a silent TCP target stays usable.
				return nil
			}
			return errors.New("candidate sent a partial SSH banner")
		}
	}
	if !bytes.HasPrefix(banner, []byte(sshBannerPrefix)) {
		return fmt.Errorf("candidate did not send an %s banner", sshBannerPrefix)
	}
	return nil
}
