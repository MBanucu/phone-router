package backoff

import (
	"context"
	"fmt"
	"math"
	"time"
)

// Policy configures exponential retry delay with jitter.
type Policy struct {
	Initial    time.Duration
	Max        time.Duration
	Multiplier float64
	Jitter     float64
}

// Default returns the production retry schedule: 1 s doubling to 30 s.
func Default() Policy {
	return Policy{
		Initial:    time.Second,
		Max:        30 * time.Second,
		Multiplier: 2,
		Jitter:     0.5,
	}
}

// Delay returns the capped exponential delay for attempt (1-based) scaled by
// random in [0,1] into [base*(1-Jitter), base].
func (p Policy) Delay(attempt int, random float64) time.Duration {
	if attempt < 1 {
		attempt = 1
	}
	base := float64(p.Initial) * math.Pow(p.Multiplier, float64(attempt-1))
	if math.IsInf(base, 0) || math.IsNaN(base) || base > float64(p.Max) {
		base = float64(p.Max)
	}
	if p.Jitter > 0 {
		if math.IsNaN(random) || random < 0 {
			random = 0
		}
		if random > 1 {
			random = 1
		}
		base *= 1 - p.Jitter + p.Jitter*random
	}
	return time.Duration(base)
}

// Validate checks that the policy fields are usable.
func (p Policy) Validate() error {
	if p.Initial <= 0 {
		return fmt.Errorf("initial delay must be positive: %s", p.Initial)
	}
	if p.Max <= 0 || p.Max < p.Initial {
		return fmt.Errorf("max delay %s must be at least initial delay %s", p.Max, p.Initial)
	}
	if p.Multiplier < 1 {
		return fmt.Errorf("multiplier must be at least 1: %v", p.Multiplier)
	}
	if p.Jitter < 0 || p.Jitter > 1 {
		return fmt.Errorf("jitter must be between 0 and 1: %v", p.Jitter)
	}
	return nil
}

// Wait blocks for delay or until ctx is done.
func Wait(ctx context.Context, delay time.Duration) error {
	timer := time.NewTimer(delay)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}
