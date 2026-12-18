package client

import (
	"context"
	"fmt"
	"time"
)

func (c *Client) leaseTimingFor(lease Lease, now time.Time) leaseTiming {
	delta, plausible := leaseDelta(lease.RotateBy, now.UnixMilli())
	if c.leaseInterval > 0 {
		rotateAfter := c.leaseInterval
		if plausible {
			rotateAfter = delta
		}
		return leaseTiming{window: c.leaseInterval, rotateAfter: rotateAfter}
	}
	if plausible {
		return leaseTiming{window: delta, rotateAfter: delta}
	}
	return leaseTiming{window: defaultLeaseWindow, rotateAfter: defaultLeaseWindow}
}

// leaseDelta treats a rotateBy in the past or absurdly far in the future as
// clock skew instead of trusting it and spinning rotation/heartbeat loops.
func leaseDelta(rotateBy, nowMillis int64) (time.Duration, bool) {
	if nowMillis < 0 || rotateBy <= nowMillis {
		return 0, false
	}
	maxMillis := maxLeaseWindow.Milliseconds()
	if rotateBy-nowMillis > maxMillis {
		return 0, false
	}
	return time.Duration(rotateBy-nowMillis) * time.Millisecond, true
}

func (c *Client) heartbeatLoop(
	ctx context.Context,
	session *connectionSession,
	service string,
	lease Lease,
	timing leaseTiming,
	fail func(error)) {
	interval := timing.window / 3
	if interval <= 0 {
		return
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			if c.isDisabled(service) {
				return
			}
			if err := c.sendHeartbeat(ctx, session, service, lease.Generation); err != nil {
				if ctx.Err() == nil {
					fail(fmt.Errorf("heartbeat for %s: %w", service, err))
				}
				return
			}
		}
	}
}

func (c *Client) sendHeartbeat(
	ctx context.Context,
	session *connectionSession,
	service string,
	generation int64) error {
	payload, err := encodeHeartbeat(service, generation, c.endpointHealth(service))
	if err != nil {
		return err
	}
	return c.writeSessionText(ctx, session, payload)
}

func (c *Client) endpointHealth(service string) string {
	c.mu.Lock()
	defer c.mu.Unlock()
	if _, ok := c.endpoints[service]; ok {
		return "healthy"
	}
	return "unhealthy"
}

func (c *Client) deadlineLoop(
	ctx context.Context,
	session *connectionSession,
	service string,
	timing leaseTiming,
	fail func(error)) {
	if timing.rotateAfter <= 0 {
		return
	}
	timer := time.NewTimer(timing.rotateAfter)
	defer timer.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-timer.C:
			if c.isDisabled(service) {
				return
			}
			err := c.rotateService(ctx, session, serverAction{service: service})
			if err != nil {
				if ctx.Err() == nil {
					fail(fmt.Errorf("rotate tunnel for %s at lease deadline: %w", service, err))
				}
				return
			}
			if timing.window <= 0 {
				return
			}
			timer.Reset(timing.window)
		}
	}
}
