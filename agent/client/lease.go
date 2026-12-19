package client

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

type onDemandLease struct {
	provider   string
	endpoint   string
	generation int64
	expiresAt  int64
}

type leaseRequestFailure struct {
	code   string
	reason string
}

func (c *Client) handleLeaseRequest(
	ctx context.Context,
	session *connectionSession,
	request leaseRequest) {
	lease, failure := c.ensureLeaseEndpoint(ctx, session, request)
	if failure != nil {
		c.sendLeaseError(ctx, session, request, failure.code, failure.reason)
		return
	}
	payload, err := encodeLeaseResponse(
		request, lease.provider, lease.endpoint, lease.generation, lease.expiresAt)
	if err != nil {
		c.reportTunnelError(request.service, err)
		c.sendLeaseError(ctx, session, request, "unavailable", "lease response unavailable")
		return
	}
	if err := c.writeSessionText(ctx, session, payload); err != nil && ctx.Err() == nil {
		c.reportTunnelError(
			request.service, fmt.Errorf("send lease response for %s: %w", request.service, err))
	}
}

func (c *Client) sendLeaseError(
	ctx context.Context,
	session *connectionSession,
	request leaseRequest,
	code string,
	reason string) {
	payload, err := encodeLeaseError(request, code, reason)
	if err != nil {
		c.reportTunnelError(request.service, err)
		return
	}
	if err := c.writeSessionText(ctx, session, payload); err != nil && ctx.Err() == nil {
		c.reportTunnelError(
			request.service, fmt.Errorf("send lease error for %s: %w", request.service, err))
	}
}

func (c *Client) ensureLeaseEndpoint(
	ctx context.Context,
	session *connectionSession,
	request leaseRequest) (onDemandLease, *leaseRequestFailure) {
	if c.isDisabled(request.service) {
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "service disabled"}
	}
	c.mu.Lock()
	service, configured := c.serviceConfigs[request.service]
	admission, admitted := session.leases[request.service]
	c.mu.Unlock()
	if !configured {
		return onDemandLease{}, &leaseRequestFailure{code: "not_found", reason: "service not configured"}
	}
	if !admitted {
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "service not admitted"}
	}
	if c.nowMillis() >= request.deadline {
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "request deadline passed"}
	}
	lock := c.rotateLockFor(request.service)
	if lock == nil {
		return onDemandLease{}, &leaseRequestFailure{code: "not_found", reason: "service not configured"}
	}
	lock.Lock()
	defer lock.Unlock()
	if c.isDisabled(request.service) {
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "service disabled"}
	}
	if c.nowMillis() >= request.deadline {
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "request deadline passed"}
	}
	if lease, ok := c.currentLease(request.service, admission.Generation); ok {
		return lease, nil
	}
	if !service.OnDemand {
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "lease not running"}
	}
	attempt, failure := c.prepareLeaseAttempt(service)
	if failure != nil {
		return onDemandLease{}, failure
	}
	c.mu.Lock()
	parent := c.lifecycleCtx
	c.mu.Unlock()
	if parent != nil {
		attempt.supervisor.Start(parent)
	} else {
		attempt.supervisor.Start(ctx)
	}
	wait := c.rotationTimeout
	remaining := time.Duration(request.deadline-c.nowMillis()) * time.Millisecond
	if remaining <= 0 {
		c.abandonLeaseAttempt(attempt, request.service)
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "request deadline passed"}
	}
	if remaining < wait {
		wait = remaining
	}
	timer := time.NewTimer(wait)
	var waitErr error
	select {
	case waitErr = <-attempt.ready:
	case <-timer.C:
		waitErr = errors.New("lease request timed out")
	case <-ctx.Done():
		waitErr = ctx.Err()
	}
	if !timer.Stop() {
		select {
		case <-timer.C:
		default:
		}
	}
	if waitErr != nil {
		c.abandonLeaseAttempt(attempt, request.service)
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "lease unavailable"}
	}
	if err := c.promoteAttempt(request.service, attempt); err != nil {
		c.abandonLeaseAttempt(attempt, request.service)
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "lease unavailable"}
	}
	c.mu.Lock()
	endpoint, ok := c.endpoints[request.service]
	token := c.endpointTokens[request.service]
	c.mu.Unlock()
	if !ok || token != attempt.token || endpoint.ExpiresAt <= c.nowMillis() {
		c.abandonLeaseAttempt(attempt, request.service)
		return onDemandLease{}, &leaseRequestFailure{code: "unavailable", reason: "lease unavailable"}
	}
	return onDemandLease{
		provider:   endpoint.Provider,
		endpoint:   endpoint.Address,
		generation: admission.Generation,
		expiresAt:  endpoint.ExpiresAt,
	}, nil
}

func (c *Client) currentLease(service string, generation int64) (onDemandLease, bool) {
	c.mu.Lock()
	endpoint, ok := c.endpoints[service]
	c.mu.Unlock()
	if !ok || endpoint.ExpiresAt <= c.nowMillis() {
		return onDemandLease{}, false
	}
	return onDemandLease{
		provider:   endpoint.Provider,
		endpoint:   endpoint.Address,
		generation: generation,
		expiresAt:  endpoint.ExpiresAt,
	}, true
}

func (c *Client) prepareLeaseAttempt(service config.Service) (*tunnelAttempt, *leaseRequestFailure) {
	c.mu.Lock()
	attempt := c.current[service.Name]
	if attempt != nil {
		attempt.pending = true
		attempt.hasEndpoint = false
		if c.endpointTokens[service.Name] == attempt.token {
			delete(c.endpoints, service.Name)
			delete(c.endpointTokens, service.Name)
		}
	}
	c.mu.Unlock()
	if attempt != nil {
		return attempt, nil
	}
	created, err := c.newAttempt(service, false)
	if err != nil {
		return nil, &leaseRequestFailure{code: "unavailable", reason: "tunnel unavailable"}
	}
	c.mu.Lock()
	created.pending = true
	created.hasEndpoint = false
	c.mu.Unlock()
	return created, nil
}

func (c *Client) abandonLeaseAttempt(attempt *tunnelAttempt, service string) {
	c.mu.Lock()
	if c.current[service] == attempt {
		delete(c.current, service)
	}
	delete(c.attempts, attempt.token)
	if c.endpointTokens[service] == attempt.token {
		delete(c.endpoints, service)
		delete(c.endpointTokens, service)
		if c.session != nil {
			delete(c.session.registered, service)
		}
	}
	c.mu.Unlock()
	attempt.supervisor.Stop()
}
