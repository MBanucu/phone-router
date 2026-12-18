package client

import (
	"context"
	"time"

	"github.com/MBanucu/phone-router/agent/backoff"
)

// Backoff configures exponential reconnect delay with jitter.
type Backoff = backoff.Policy

// DefaultBackoff returns the production reconnect schedule: 1 s doubling to 30 s.
func DefaultBackoff() Backoff {
	return backoff.Default()
}

func waitForRetry(ctx context.Context, delay time.Duration) error {
	return backoff.Wait(ctx, delay)
}
