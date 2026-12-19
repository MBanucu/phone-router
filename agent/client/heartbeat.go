package client

import (
	"context"
	"fmt"
	"time"
)

func (c *Client) leaseTimingFor(lease Lease, now time.Time) leaseTiming {
	delta, plausible := leaseDelta(lease.RotateBy, now.UnixMilli())
	timing := leaseTiming{window: defaultLeaseWindow, rotateAfter: defaultLeaseWindow}
	if c.leaseInterval > 0 {
		timing = leaseTiming{window: c.leaseInterval, rotateAfter: c.leaseInterval}
		if plausible {
			timing.rotateAfter = delta
		}
	} else if plausible {
		timing = leaseTiming{window: delta, rotateAfter: delta}
	}
	if lease.DirectoryRotation {
		timing.rotateAfter = 0
	}
	return timing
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
