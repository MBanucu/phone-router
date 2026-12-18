package client

import (
	"context"
	"fmt"
	"math"
	"time"
)

// Backoff configures exponential reconnect delay with jitter.
type Backoff struct {
	Initial    time.Duration
	Max        time.Duration
	Multiplier float64
	Jitter     float64
}

// DefaultBackoff returns the production reconnect schedule: 1 s doubling to 30 s.
func DefaultBackoff() Backoff {
	return Backoff{
		Initial:    time.Second,
		Max:        30 * time.Second,
		Multiplier: 2,
		Jitter:     0.5,
	}
}

// Delay returns the capped exponential delay for attempt (1-based) scaled by
// random in [0,1] into [base*(1-Jitter), base].
func (b Backoff) Delay(attempt int, random float64) time.Duration {
	if attempt < 1 {
		attempt = 1
	}
	base := float64(b.Initial) * math.Pow(b.Multiplier, float64(attempt-1))
	if math.IsInf(base, 0) || math.IsNaN(base) || base > float64(b.Max) {
		base = float64(b.Max)
	}
	if b.Jitter > 0 {
		if math.IsNaN(random) || random < 0 {
			random = 0
		}
		if random > 1 {
			random = 1
		}
		base *= 1 - b.Jitter + b.Jitter*random
	}
	return time.Duration(base)
}

func (b Backoff) validate() error {
	if b.Initial <= 0 {
		return fmt.Errorf("initial delay must be positive: %s", b.Initial)
	}
	if b.Max <= 0 || b.Max < b.Initial {
		return fmt.Errorf("max delay %s must be at least initial delay %s", b.Max, b.Initial)
	}
	if b.Multiplier < 1 {
		return fmt.Errorf("multiplier must be at least 1: %v", b.Multiplier)
	}
	if b.Jitter < 0 || b.Jitter > 1 {
		return fmt.Errorf("jitter must be between 0 and 1: %v", b.Jitter)
	}
	return nil
}

func waitForRetry(ctx context.Context, delay time.Duration) error {
	timer := time.NewTimer(delay)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}
