---
title: "Resolver agent mode and local DNS server (#329)"
description: "The Go agent gains a resolver mode with a loopback-only UDP DNS server for a configured directory suffix: it answers A/AAAA from /_resolve with a generation/expiry-fenced lookup cache, forwards other names upstream, and fails closed on malformed, expired, revoked or unreachable lookups."
status: accepted
date: 2026-12-19
tags: [agent, go, resolver, dns, architecture, epic-10]
type: decision
---

# Resolver agent mode and local DNS server (#329)

History: directory lookup name semantics were clarified in
[decision 0160](0162-directory-name-resolution-e2e-smoke.md): the resolver
looks up the full directory name (`<service>.<suffix>`) while validating the
service prefix. The single `resolver.upstream` field now accepts either a
UDP `host:port` or a DoH URL and removes `upstreamDoH` and UDP fallback
(#354, PR #358); see `docs/wiki/resolver.md`.

## Decision

- Add `phone-router-agent [--config FILE] resolver` as a new agent mode and
  `agent/resolver` package. The config gains an optional `resolver` block:
  `listen` (required loopback `host:port`, never wildcard or public),
  `suffix` (required directory suffix such as `dir` or a domain you own,
  normalized lowercase), `upstream` (required DNS `host:port` for all
  non-directory names), and `answer` (optional IP, default `127.0.0.1`).
  A config with a `resolver` block may omit `services`; live and daemon modes
  still require services.
- The local UDP DNS server owns `<directory-service>.<suffix>` names:
  - A query returns one A record with the configured answer IP (or AAAA for
    an IPv6 answer); the opposite address family and other record types get
    NOERROR/NODATA. The record TTL is bounded by the remaining lookup lease
    expiry and 30 s.
  - Names outside the configured suffix are forwarded to the upstream UDP
    resolver with a 2 s timeout and response ID/QR validation; an upstream
    failure returns SERVFAIL.
  - Directory names that are invalid service identifiers or unknown get
    NXDOMAIN without forwarding; non-IN classes get REFUSED; unsupported
    opcodes get NOTIMP; malformed packets get FORMERR or are dropped and never
    crash the server.
- Directory lookups use the existing `GET /_resolve/<service>` client with the
  configured agent bearer and 5 s timeout. The resolver caches lookups by
  service and never downgrades generation:
  - fresh cache (30 s and before `expiresAt`) answers without a directory
    call; concurrent lookups for the same service are coalesced;
  - after the cache TTL, a newer/equal generation refreshes the entry; a lower
    generation never replaces an unexpired entry;
  - a directory `ErrUnreachable` may serve an unexpired cached entry until its
    lease expiry, then fails closed as SERVFAIL; 404/revocation removes the
    cached entry and returns NXDOMAIN; auth failures and malformed lookups
    fail closed without stale fallback.
- Operational hardening: listener and upstream I/O run per query with at most
  64 in-flight packet handlers (drop on overflow), no blocking I/O under the
  cache mutex, loopback-only bind, 4096-byte DNS packet bound, 255-byte name
  and 20-pointer-jump limits, and token-free logs (`resolver listening` plus
  warnings). The resolver does not proxy data or store leases: answering the
  configured local answer IP (default `127.0.0.1`) is the handoff point for
  the separate SNI/Host local proxy (#330), while on-demand lease control
  remains #331/#332.

## Rationale

This is the resolver role from the architecture space: clients ask the local
DNS server for a directory name, the resolver asks device B through its
outbound control path, and data later uses the finished endpoint lease. DNS
wire code is kept small and in-repo because `coder/websocket` remains the
Go agent's only dependency, and the configurable suffix avoids prematurely
locking a TLD while still supporting a real owned domain for future TLS.
Caching by generation and lease expiry keeps the control plane off every DNS
query while failing closed as soon as a name expires, is revoked, or the
directory cannot be reached past its lease.

## Alternatives rejected

- Hardcoding `.dir`: the architecture leaves the suffix/naming choice open and
  a real owned domain may be used later for TLS certificates.
- Returning the current tunnel endpoint IP in DNS: lease addresses are
  hostnames and rotate; DNS TTLs would stale-cache them, and TLS still needs a
  stable local name. Returning `127.0.0.1` (configurable) lets the local proxy
  own lease switching.
- Binding a public or wildcard address: turns device C into an open resolver
  and exposes it to LAN/WAN amplification; local DNS is loopback-only.
- Serving stale lookups past `expiresAt` or on 404/auth errors: would keep
  revoked/expired names answering; only a temporary directory outage may reuse
  an unexpired cached entry.
- Adding a DNS library: violates the single-dependency rule for a small
  question/forward protocol; the codec is bounded and tested here.

## Verification

Red then green Go tests: `TestLoadAcceptsResolverConfigWithoutServicesAndNormalizes`,
`TestLoadRejectsInvalidResolverConfigFailClosed`,
`TestServerAnswersDirectoryNameWithConfiguredAddressAndCachesLookup`,
`TestServerServesIPv6AnswerForAAAAOnly`,
`TestServerReturnsNXDomainForUnknownOrInvalidDirectoryNames`,
`TestServerForwardsNonDirectoryNamesToUpstream`,
`TestServerServesUnexpiredStaleCacheWhenDirectoryUnreachableAndFailsClosedAfterExpiry`,
`TestServerReturnsFormErrForMalformedQueryAndKeepsServing`,
`TestResolveCacheIsGenerationMonotonicAndExpiresFailClosed`,
`TestResolveRemovesCachedServiceOnNotFound`,
`TestResolveCoalescesConcurrentLookupsForSameService`,
`TestNewRejectsMissingResolverConfig`,
`TestRunResolverModeAnswersDirectoryNameThroughDirectoryLookup`,
`TestRunResolverModeFailsClosedWithoutResolverConfig`; `gofmt`, `go vet
./...` and `go test ./...` green. Wiki topic page `docs/wiki/resolver.md`,
architecture/protocol/use-cases/state updates, and the gadget-agent skill
document the mode.
