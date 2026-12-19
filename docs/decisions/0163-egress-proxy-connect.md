---
title: "Egress proxy CONNECT support for resolver probe and local-proxy (#354)"
description: "Add an explicit opt-in egressProxy/egressProxyFile/env HTTP CONNECT dialer shared by resolver lease probing, local-proxy forwarding and optional resolver DoH, with credential guidance, loopback/NO_PROXY bypass, IPv6, 2xx/auth handling, half-close and fail-closed errors."
status: accepted
date: 2026-12-19
tags: [agent, resolver, local-proxy, egress, proxy, connect, security]
type: decision
---

# Egress proxy CONNECT support for resolver probe and local-proxy (#354)

## Decision

- Add explicit opt-in `egressProxy` config (proxy URL string, for example
  `http://user:pass@proxy.example:3128`), `egressProxyFile` (path resolved
  like `tokenFile`, max 4 KiB) and `PHONE_ROUTER_EGRESS_PROXY` environment
  override. The environment value wins when non-empty, then the file, then
  inline `egressProxy`; setting both inline and file fails validation. With
  none set, resolver probing, local-proxy and DoH keep direct dialing
  unchanged. Only `http`/`https` proxy origins without path/query/fragment
  are accepted; invalid config fails validation fail-closed. When the
  environment overrides configured `egressProxy`/`egressProxyFile`, a
  credential-free warning says so.
- Proxy credentials are URL userinfo supplied through the environment,
  `egressProxyFile` or the config file, never argv. Inline credentials in the
  config file and group/world-readable `egressProxyFile`/config files emit a
  credential-free warning recommending `PHONE_ROUTER_EGRESS_PROXY` or a 0600
  file; all CLI modes print config warnings to stderr from one loader path.
  Permission checks use the opened file descriptor, and `egressProxyFile`
  rejects symlinks and non-regular files before use. `--print-config` renders
  userinfo as `[REDACTED]`, keeps `egressProxyFile`/`noProxy`, and
  config/dial/proxy errors and runtime logs never include the URL userinfo,
  credentials or `Proxy-Authorization` header.
- Add `agent/egressproxy.Dialer` as the one shared HTTP CONNECT dialer:
  dial the proxy over TCP (TLS for `https://` proxies) with dual-stack Happy
  Eyeballs and canonicalized bracketed IPv6/IPv4 literals, send
  `CONNECT host:port HTTP/1.1` with `Host` and optional Basic
  `Proxy-Authorization`, accept any bounded `2xx` response, parse a
  `Proxy-Authenticate` challenge for `407` into a bounded sanitized
  credential-free error, preserve buffered tunnel bytes, clear handshake
  deadlines and delegate half-close (`CloseWrite`/`CloseRead`) before/while
  relaying. Non-`2xx`, malformed, oversized or failed-connect responses fail
  closed with credential-free errors.
- Respect explicit `noProxy` config plus `NO_PROXY`/`no_proxy` environment
  override captured at config load: comma-separated exact/suffix names
  (including `.example` and `*.example` forms), optional `:port`, IP
  addresses, CIDR ranges and `*` bypass CONNECT and dial directly; matching
  is case-insensitive and trailing dots are ignored. Loopback targets
  (`localhost`, `*.localhost`, `127.0.0.0/8`, `::1`) always bypass the proxy
  by default so local traffic never hits it.
- Wire the shared dialer into both resolver paths:
  - `resolve.NewProberWithDialer` feeds `ProbeEndpoint` TCP connects and
    HTTP(S) HEAD probes through the dialer, and `resolver.New` uses it when
    `egressProxy` is set, so directory-name DNS probes go through CONNECT and
    failed proxies return `ErrProbeFailed`/SERVFAIL after bounded attempts.
    Endpoint probes use a 2.5 s per-attempt timeout adapted to the remaining
    query budget across 2 bounded attempts by default, and the resolver query
    budget and local-proxy lookup budget are 5 s so DNS stays inside common
    client timeouts. Accepted leases are probed on every lookup (no positive
    probe cache that could mask a dead lease for 5 s).
  - `localproxy.NewServer` uses the same dialer for its lease probe and for
    `dialUpstream` forwarding, wired from the CLI config; failed or missing
    proxy responses close the client connection before any origin bytes flow
    (including local-proxy TLS wrapping over the tunneled connection).
- Directory lookup continues using existing HTTPS proxy environment behavior.
  Resolver non-directory upstream DNS stays direct UDP unless
  `resolver.upstreamDoH` is set: an `https` DoH URL with a path (plain `http`
  allowed only on loopback for tests, no userinfo/query/fragment) makes the
  resolver POST `application/dns-message` through the same explicit egress
  dialer, require HTTP 200 and validate the bounded DNS response before
  relaying. DoH is primary; a configured UDP `upstream` is an explicit
  fallback, while DoH-only deployments fail closed to SERVFAIL instead of
  silently leaking plaintext DNS. Forwarded answers are not cached in the
  resolver (upstream TTLs stay authoritative) and failure logs omit query
  names; malformed/oversized/failed DoH replies return SERVFAIL.
- Add opt-in live smoke `TestLiveEgressProxySmoke` (skipped unless
  `PHONE_ROUTER_LIVE_EGRESS_PROXY` is set; optional
  `PHONE_ROUTER_LIVE_EGRESS_PROXY_USER`/`_PASSWORD` carry credentials out of
  the URL string, and `PHONE_ROUTER_LIVE_EGRESS_TARGET` overrides the default
  `example.com:443`) that performs a real CONNECT plus TLS handshake and
  ignores ambient `NO_PROXY`; CI stays hermetic.
- Add `config/egress-proxy.json.example` with `egressProxyFile`, `noProxy`,
  per-service `rewriteHost` and resolver `upstreamDoH`/`upstream`.

## Rationale

A proxy-only VM can reach the directory over HTTPS via its environment proxy,
but the resolver's lease probe and local-proxy deliberately dial the endpoint
lease directly and bypass proxy environment settings, so the TLS handshake is
intercepted and fails. A single explicit opt-in HTTP CONNECT dialer fixes both
outbound paths consistently without silently inheriting ambient proxy settings,
and keeping credentials only in memory with a redacted rendering prevents
secrets from landing in logs or diagnostics.

## Alternatives rejected

- Having the probe/local-proxy silently honor `HTTP_PROXY`/`HTTPS_PROXY`:
  changes behavior for existing deployments without opt-in and makes failures
  depend on ambient shell state.
- Separate direct and proxy implementations for lease probe and local-proxy:
  duplicates CONNECT formatting, auth and response-bounds logic and risks the
  two paths drifting.
- Passing credentials as CLI flags or logging the proxy URL:
  exposes secrets in process listings and logs.
- Requiring SOCKS support: the observed sandbox allows HTTP CONNECT only.
- Leaving public-name DNS on direct UDP in proxy-only environments: optional
  `upstreamDoH` reuses the same dialer and DNS wire validation with minimal
  new surface, so it is implemented here rather than deferred.
- Rewriting the upstream Host unconditionally: it breaks virtual-host
  origins and is now explicit per-service `rewriteHost` config (or global
  `--rewrite-host` CLI override) opt-in (decision 0164).

## Scope

Production code and tests: `agent/egressproxy`, `agent/config`,
`agent/resolve`, `agent/resolver`, `agent/localproxy`,
`agent/cmd/phone-router-agent`, fake CONNECT test fixture; docs use case 6
with per-step diagrams and wiki. No Android app, ngrok/domain, live phone
setup, tunnel provider or public name DNS change.

## Verification

TDD red first: new `egressproxy` package tests failed with
`no non-test Go files`, config tests failed on undefined `EgressProxy` /
`EgressProxyEnv`, and resolve/localproxy/resolver wiring tests failed on
missing dialer/config fields. Review follow-up red: undefined `Warnings`,
`UpstreamDoH`, `RewriteHost`, `CloseWrite`/`CloseRead`; `2xx` status rejected;
407 lacked auth challenge; loopback hit the proxy; IPv6 was not canonical;
probe cache missed and timeout cap stayed at 100 ms; virtual-host Host rewrite
and absolute-form/HTTP/1.0 requests failed. Second-review follow-up red: a
cached probe masked a dead lease, default budgets were 12 s, DoH did not fall
back to a configured UDP upstream, per-service `rewriteHost` was unknown,
symlink `egressProxyFile` was accepted, plaintext DoH to a private host was
accepted, and env overrides raised no warning. Green: full `go test ./...`,
focused config/resolve/localproxy/resolver/egressproxy/cmd tests, docs checks
and opt-in live smoke (skipped without env) pass; full verification is
recorded in the PR body.
