---
title: "Egress proxy CONNECT support for resolver probe and local-proxy (#354)"
description: "Add an explicit opt-in egressProxy config/env HTTP CONNECT dialer shared by resolver lease probing and local-proxy forwarding, with credentials never logged, NO_PROXY bypass and fail-closed errors."
status: accepted
date: 2026-12-19
tags: [agent, resolver, local-proxy, egress, proxy, connect, security]
type: decision
---

# Egress proxy CONNECT support for resolver probe and local-proxy (#354)

## Decision

- Add explicit opt-in `egressProxy` config (proxy URL string, for example
  `http://user:pass@proxy.example:3128`) and `PHONE_ROUTER_EGRESS_PROXY`
  environment override. The environment value wins when non-empty; with
  neither set, resolver probing and local-proxy keep direct dialing unchanged.
  Only `http`/`https` proxy origins without path/query/fragment are accepted;
  invalid config fails validation fail-closed.
- Proxy credentials are URL userinfo supplied through the environment or the
  config file, never argv. `--print-config` renders userinfo as `[REDACTED]`,
  keeping scheme/host/port, and config/dial/proxy errors and runtime logs
  never include the URL userinfo, credentials or `Proxy-Authorization`
  header.
- Add `agent/egressproxy.Dialer` as the one shared HTTP CONNECT dialer:
  dial the proxy over TCP (TLS for `https://` proxies), send
  `CONNECT host:port HTTP/1.1` with `Host` and optional Basic
  `Proxy-Authorization`, require a bounded `200` response (bounded header line,
  total header bytes and header count), preserve any buffered tunnel bytes and
  clear handshake deadlines before relaying. Non-`200`, malformed, oversized
  or failed-connect responses fail closed with credential-free errors.
- Respect `NO_PROXY` (falling back to lowercase `no_proxy`) captured at config
  load: comma-separated exact/suffix names (including `.example` and
  `*.example` forms), optional `:port`, IP addresses, CIDR ranges and `*`
  bypass CONNECT and dial directly; matching is case-insensitive and trailing
  dots are ignored.
- Wire the shared dialer into both resolver paths:
  - `resolve.NewProberWithDialer` feeds `ProbeEndpoint` TCP connects and
    HTTP(S) HEAD probes through the dialer, and `resolver.New` uses it when
    `egressProxy` is set, so directory-name DNS probes go through CONNECT and
    failed proxies return `ErrProbeFailed`/SERVFAIL after bounded attempts.
  - `localproxy.NewServer` uses the same dialer for its lease probe and for
    `dialUpstream` forwarding, wired from the CLI config; failed or missing
    proxy responses close the client connection before any origin bytes flow
    (including local-proxy TLS wrapping over the tunneled connection).
- Directory lookup continues using existing HTTPS proxy environment behavior;
  resolver non-directory upstream DNS stays direct UDP for now. DoH through
  the egress proxy for public names is a separate follow-up and is not
  claimed here.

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
- Requiring SOCKS support or a DoH resolver in this change: the observed
  sandbox allows HTTP CONNECT only, and public-name DoH has separate protocol
  and configuration design work.

## Scope

Production code and tests: `agent/egressproxy`, `agent/config`,
`agent/resolve`, `agent/resolver`, `agent/localproxy`,
`agent/cmd/phone-router-agent`, fake CONNECT test fixture; docs use case 5 and
wiki. No Android app, ngrok/domain, live phone setup, tunnel provider or public
name DNS change.

## Verification

TDD red first: new `egressproxy` package tests failed with
`no non-test Go files`, config tests failed on undefined `EgressProxy` /
`EgressProxyEnv`, and resolve/localproxy/resolver wiring tests failed on
missing dialer/config fields. Green: focused Go tests for fake-CONNECT
tunneling, Basic auth, credential-free failures, malformed/oversized
responses, `NO_PROXY`, resolver probe and local-proxy forwarding pass; full Go
suite and docs checks are recorded in the PR body.
