---
title: "Resolver endpoint lease probe and failure repeat (#338)"
description: "The Go resolver and local proxy probe each directory endpoint lease directly through its public address before use, discard failed candidates, re-request the lease from the directory a bounded number of times, and keep an unexpired cached generation answering while a failed replacement is retried."
status: accepted
date: 2026-12-19
tags: [agent, go, resolver, probe, lease, epic-10]
type: decision
---

# Resolver endpoint lease probe and failure repeat (#338)

## Decision

- Add shared `resolve.LeaseResolver` (and `resolve.ProbeFunc`,
  `resolve.LeaseSource`/`LeaseSourceFunc`) around a directory lookup source:
  - validate each lookup at the boundary (service match, shape, future
    expiry) before probing; invalid, expired, 404, auth and malformed
    responses fail closed without probing or retrying;
  - probe the exact `lookup.Endpoint` lease address clients would use, not
    the candidate list, fallback or publisher origin;
  - a failed probe discards that candidate, never returns it, and requests
    the directory lookup again ("failure repeat") up to a bounded attempt
    count (default 3, configurable `LeaseAttempts`/`Attempts`);
  - after all attempts fail return `ErrProbeFailed` with bounded detail;
    probe timeout defaults to 2 s (`LeaseProbeTimeout`/`ProbeTimeout`) and is
    derived from the caller context so cancellation and slow peers are
    bounded.
- Add `resolve.(*Prober).ProbeEndpoint(ctx, endpoint)`:
  - `http(s)://` endpoints get a direct `HEAD` without directory bearer,
    proxy environment or redirect following; status below 500 is reachable,
    5xx and transport errors fail closed;
  - `tcp://host:port` and `host:port` endpoints get a bounded TCP connect;
  - malformed, credential-bearing, unsupported-scheme or whitespace/control
    endpoint strings fail closed.
  - `NewProberWithRootCAs` lets the local proxy probe HTTPS endpoints with the
    same configured test/root pool it uses for data; nil keeps system roots.
- Wire the shared resolver into both production resolver surfaces:
  - `agent/resolver` (`phone-router-agent resolver` local DNS mode):
    production `resolve.Client` lookups are wrapped by `LeaseResolver`;
    DNS only caches/answers an endpoint after a successful probe. On
    replacement probe failure an unexpired cached generation keeps answering
    (with a warning) until its `expiresAt`; without an unexpired cached entry
    the query fails closed as SERVFAIL/NXDOMAIN as before. The failure-repeat
    lookup retry happens inside the existing per-service singleflight and
    outside the cache mutex.
  - `agent/localproxy` (`phone-router-agent local-proxy`): looks up through
    `LeaseResolver` before forwarding; the probe must succeed before any
    client bytes are sent, the accepted lease is the same endpoint dialed for
    data, failed candidates receive no data request, and all-failed attempts
    close the client connection fail-closed. The existing 5 s lookup context
    bounds the whole probe/repeat sequence per connection.
- Options `LeaseAttempts`/`ProbeTimeout`/`ProbeFunc` exist on both Go surfaces
  for tests and tuning; production defaults are always probed, never skipped.
  No config file change or new dependency is required.

## Scope boundary

Implements the resolver side of use case 3 step 3 and its red failure chain
from `docs/use-cases/03-switching-endpoint-leases/README.md`: probe the
published generation through the exact public lease, discard failed
candidates, repeat the directory request on failure, switch data only on
success, and keep the old generation serving while an unexpired cached entry
exists. Directory-owned lease control/rotation (#331), lease protocol
message schema work (#337), TLS naming (#339), stream migration (#340), and
A/B/C end-to-end smoke (#341) remain separate.

## Rationale

The directory is control plane only and owns no lease state; a resolver that
trusts `/_resolve` blindly can hand clients a dead publisher endpoint after a
tunnel rotation. Probing the exact public address clients will use proves the
end-to-end path before caching the lookup or sending bytes, while repeating
the directory request triggers the directory's on-demand lease path again.
Bounding attempts and per-probe time keeps a broken/hostile endpoint from
stalling DNS or proxy workers, and retaining an unexpired cached generation
keeps the prior generation serving during a failed switch.

## Alternatives rejected

- Probe the publisher origin or local loopback upstream instead of the public
  lease: does not prove the public tunnel address clients will use.
- Probe only `lookup.Candidates`: on-demand lookups return an endpoint lease
  with empty candidates, and the lease is the exact public address.
- Follow directory-trust without probing: serves dead leases and violates the
  probe-before-switch contract.
- Unbounded retry or no timeout: a dead publisher stalls DNS/proxy workers and
  amplifies directory requests.
- Send the directory bearer token on endpoint probes or follow redirects:
  leaks control-plane credentials to the origin/publisher or probes off-list
  hosts.
- Retry malformed/expired/404/auth lookups: those are fail-closed terminal
  outcomes, not transient failed lease candidates.
- Cache failed candidates or downgrade the current generation: would keep
  serving a dead address or let a stale failed generation replace a serving
  one.

## Verification

Red test commit (`92bda33`): `go test ./resolve ./resolver ./localproxy
./cmd/phone-router-agent` showed undefined `ProbeEndpoint`, `NewLeaseResolver`,
`LeaseSourceFunc`, `DefaultLeaseAttempts`, `ErrProbeFailed`, unknown
`ProbeFunc` options, and the CLI resolver test `directory calls = 1, want 2
after failed lease probe`.

Green tests:

- `agent/resolve`: `TestProbeEndpointHTTPHeadFailsOnServerErrorWithoutBearer`,
  `TestProbeEndpointTCPConnectAndRejectUnsupportedScheme`,
  `TestProbeEndpointRejectsRedirectTargetAsUnreached`,
  `TestLeaseResolverRepeatsDirectoryLookupAfterFailedEndpointProbe`,
  `TestLeaseResolverFailsClosedAfterBoundedProbeFailures`,
  `TestLeaseResolverDoesNotRetryMalformedOrExpiredLookup`,
  `TestLeaseResolverProbeTimeoutCancelsSlowProbeAndRepeats`,
  `TestNewLeaseResolverValidatesDependenciesFailClosed`.
- `agent/resolver`: `TestResolveProbesLeaseAndRepeatsFailedCandidate`,
  `TestResolveFailsClosedWhenAllLeaseProbesFail`,
  `TestResolveKeepsUnexpiredOldGenerationWhenReplacementProbeFails`,
  `TestNewRejectsNegativeLeaseProbeOptions` plus existing cache/forwarding/
  fail-closed tests still green.
- `agent/localproxy`:
  `TestFailedEndpointProbeRequestsAnotherLeaseBeforeSendingData`,
  `TestAllFailedEndpointProbesFailClosedAfterBoundedRepeats` plus existing
  routing/TLS/expiry/cancellation tests green.
- `agent/cmd/phone-router-agent`:
  `TestRunResolverModeProbesLeaseAndRepeatsLookupAfterFailure` drives the live
  CLI resolver config -> directory HTTP lookup -> real endpoint probe ->
  UDP DNS answer, with the first failed lease repeated to the second; existing
  resolver/local-proxy CLI tests updated to use live endpoints.

All Go packages pass `gofmt`, `go vet ./...`, `go test ./...`; wiki
`resolver.md`, `use-cases.md`, `architecture.md`, `state.md`,
`agent/CONTEXT.md` updated.
