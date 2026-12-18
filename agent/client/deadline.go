package client

import (
	"context"
	"fmt"
	"time"
)

func (c *Client) setRotationDeadline(service string, timing leaseTiming) {
	c.mu.Lock()
	deadline, ok := c.deadlines[service]
	if ok && !c.disabled[service] {
		deadline.version++
		deadline.timing = timing
		deadline.due = time.Now().Add(timing.rotateAfter)
		deadline.active = timing.rotateAfter > 0
	}
	c.mu.Unlock()
	if ok {
		c.wakeDeadline(service)
	}
}

func (c *Client) clearRotationDeadline(service string) {
	c.mu.Lock()
	if deadline := c.deadlines[service]; deadline != nil {
		deadline.active = false
		deadline.version++
	}
	c.mu.Unlock()
	c.wakeDeadline(service)
}

func (c *Client) wakeDeadline(service string) {
	wake := c.deadlineWakes[service]
	if wake == nil {
		return
	}
	select {
	case wake <- struct{}{}:
	default:
	}
}

func (c *Client) rotationLoop(ctx context.Context, service string) {
	wake := c.deadlineWakes[service]
	var timer *time.Timer
	var timerC <-chan time.Time
	stopTimer := func() {
		if timer != nil {
			if !timer.Stop() {
				select {
				case <-timer.C:
				default:
				}
			}
			timer = nil
		}
		timerC = nil
	}
	defer stopTimer()
	arm := func() {
		stopTimer()
		due, ok := c.rotationDue(service)
		if !ok {
			return
		}
		delay := time.Until(due)
		if delay < 0 {
			delay = 0
		}
		timer = time.NewTimer(delay)
		timerC = timer.C
	}
	arm()
	for {
		select {
		case <-ctx.Done():
			return
		case <-wake:
			arm()
		case <-timerC:
			timer = nil
			timerC = nil
			version, ok := c.rotationDeadlineVersion(service)
			if !ok {
				continue
			}
			if c.isDisabled(service) {
				c.clearRotationDeadline(service)
				continue
			}
			err := c.rotateAtDeadline(ctx, service)
			if err != nil && ctx.Err() == nil {
				c.handleDeadlineRotationError(service, err)
			}
			c.advanceRotationDeadline(service, version)
			arm()
		}
	}
}

func (c *Client) rotationDue(service string) (time.Time, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	deadline := c.deadlines[service]
	if deadline == nil || !deadline.active || c.disabled[service] {
		return time.Time{}, false
	}
	return deadline.due, true
}

func (c *Client) rotationDeadlineVersion(service string) (uint64, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	deadline := c.deadlines[service]
	if deadline == nil || !deadline.active || c.disabled[service] {
		return 0, false
	}
	return deadline.version, true
}

func (c *Client) advanceRotationDeadline(service string, version uint64) {
	c.mu.Lock()
	defer c.mu.Unlock()
	deadline := c.deadlines[service]
	if deadline == nil || deadline.version != version || c.disabled[service] {
		return
	}
	if deadline.timing.window <= 0 {
		deadline.active = false
		return
	}
	deadline.due = time.Now().Add(deadline.timing.window)
	deadline.active = true
}

func (c *Client) rotateAtDeadline(ctx context.Context, service string) error {
	c.mu.Lock()
	session := c.session
	c.mu.Unlock()
	return c.rotateService(ctx, session, serverAction{service: service})
}

func (c *Client) handleDeadlineRotationError(service string, err error) {
	c.mu.Lock()
	session := c.session
	c.mu.Unlock()
	if session != nil {
		session.conn.CloseNow()
		return
	}
	c.reportTunnelError(service, fmt.Errorf("rotate tunnel for %s at lease deadline: %w", service, err))
}
