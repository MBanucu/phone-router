package client

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

func (c *Client) superviseService(
	ctx context.Context,
	session *connectionSession,
	action serverAction) error {
	if len(action.providers) == 0 {
		return errors.New("supervise command requires a provider order")
	}
	return c.rotateService(ctx, session, action)
}

func (c *Client) rotateService(
	ctx context.Context,
	session *connectionSession,
	action serverAction) error {
	lock := c.rotateLockFor(action.service)
	if lock == nil {
		return fmt.Errorf("unknown service %q", action.service)
	}
	lock.Lock()
	defer lock.Unlock()
	if c.isDisabled(action.service) {
		return nil
	}
	base, ok := c.serviceConfigs[action.service]
	if !ok {
		return fmt.Errorf("unknown service %q", action.service)
	}
	if err := c.checkCommandDeadline(action); err != nil {
		return err
	}
	providers, err := c.rotationProviders(action, base.Provider)
	if err != nil {
		return err
	}
	c.mu.Lock()
	old := c.current[action.service]
	c.mu.Unlock()
	return c.rotateThroughProviders(ctx, session, action, base, old, providers)
}

func (c *Client) rotateThroughProviders(
	ctx context.Context,
	session *connectionSession,
	action serverAction,
	base config.Service,
	old *tunnelAttempt,
	providers []string) error {
	var lastErr error
	for _, provider := range providers {
		if err := c.checkCommandDeadline(action); err != nil {
			return err
		}
		attempt, err := c.startReplacement(ctx, action, base, provider)
		if err != nil {
			lastErr = err
			continue
		}
		return c.commitReplacement(ctx, session, action, old, attempt)
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("no provider available for %s", action.service)
	}
	return lastErr
}

func (c *Client) startReplacement(
	ctx context.Context,
	action serverAction,
	base config.Service,
	provider string) (*tunnelAttempt, error) {
	service := base
	service.Provider = provider
	attempt, err := c.newAttempt(service, true)
	if err != nil {
		return nil, fmt.Errorf("provider %s: %w", provider, err)
	}
	if err := c.awaitAttempt(ctx, attempt, action.deadline); err != nil {
		c.retireAttempt(attempt)
		return nil, fmt.Errorf("provider %s: %w", provider, err)
	}
	return attempt, nil
}

func (c *Client) commitReplacement(
	ctx context.Context,
	session *connectionSession,
	action serverAction,
	old *tunnelAttempt,
	attempt *tunnelAttempt) error {
	if err := c.promoteAttempt(action.service, attempt); err != nil {
		c.retireAttempt(attempt)
		return err
	}
	registerErr := c.registerCurrentService(ctx, action.service)
	ackErr := registerErr
	if registerErr == nil {
		ackErr = c.acknowledgeCommand(ctx, session, action)
	}
	if old != nil && old != attempt {
		c.retireAttempt(old)
	}
	return ackErr
}

func (c *Client) checkCommandDeadline(action serverAction) error {
	if action.deadline > 0 && c.nowMillis() >= action.deadline {
		return fmt.Errorf("command %s deadline passed for %s", action.commandID, action.service)
	}
	return nil
}

func (c *Client) rotationProviders(action serverAction, configured string) ([]string, error) {
	switch action.command {
	case "", "rotate-now":
		c.mu.Lock()
		armed := append([]string(nil), c.armedProviders[action.service]...)
		c.mu.Unlock()
		if len(armed) > 0 {
			return armed, nil
		}
		return []string{configured}, nil
	case "supervise":
		return append([]string(nil), action.providers...), nil
	default:
		return nil, fmt.Errorf("unsupported rotation command %q", action.command)
	}
}

func (c *Client) rotateLockFor(service string) *sync.Mutex {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.rotateLocks[service]
}

func (c *Client) nowMillis() int64 {
	return c.clock().UnixMilli()
}

func (c *Client) awaitAttempt(
	ctx context.Context,
	attempt *tunnelAttempt,
	commandDeadline int64) error {
	wait := c.rotationTimeout
	if commandDeadline > 0 {
		remaining := time.Duration(commandDeadline-c.nowMillis()) * time.Millisecond
		if remaining <= 0 {
			return errors.New("command deadline passed")
		}
		if remaining < wait {
			wait = remaining
		}
	}
	c.mu.Lock()
	parent := c.lifecycleCtx
	c.mu.Unlock()
	if parent != nil {
		attempt.supervisor.Start(parent)
	} else {
		attempt.supervisor.Start(ctx)
	}
	timer := time.NewTimer(wait)
	defer timer.Stop()
	select {
	case err := <-attempt.ready:
		return err
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return fmt.Errorf("tunnel %s did not register within %s", attempt.service.Name, wait)
	}
}

func (c *Client) promoteAttempt(service string, attempt *tunnelAttempt) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.disabled[service] {
		return fmt.Errorf("service %s is disabled", service)
	}
	if _, ok := c.attempts[attempt.token]; !ok {
		return fmt.Errorf("tunnel attempt for %s was retired", service)
	}
	attempt.pending = false
	c.current[service] = attempt
	if attempt.hasEndpoint {
		c.endpoints[service] = attempt.endpoint
		c.endpointTokens[service] = attempt.token
	}
	return nil
}

func (c *Client) retireAttempt(attempt *tunnelAttempt) {
	service := attempt.service.Name
	c.mu.Lock()
	delete(c.attempts, attempt.token)
	wasCurrent := c.current[service] == attempt
	if wasCurrent {
		delete(c.current, service)
	}
	if !wasCurrent && c.endpointTokens[service] == attempt.token {
		delete(c.endpoints, service)
		delete(c.endpointTokens, service)
		if c.session != nil {
			delete(c.session.registered, service)
		}
	}
	c.mu.Unlock()
	attempt.supervisor.Stop()
}

func (c *Client) acknowledgeCommand(
	ctx context.Context,
	session *connectionSession,
	action serverAction) error {
	if action.commandID == "" {
		return nil
	}
	payload, err := encodeCommandAck(action.commandID, action.service)
	if err != nil {
		return err
	}
	return c.writeSessionText(ctx, session, payload)
}
