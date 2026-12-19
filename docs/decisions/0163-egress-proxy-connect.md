---
title: "Egress proxy CONNECT support for resolver probe and local-proxy (#354)"
description: "Add one opt-in HTTP CONNECT dialer shared by resolver lease probing, local-proxy forwarding and resolver DoH, with env>file>inline config precedence, credential-free warnings, explicit noProxy, adaptive probing within 5s and a single upstream field."
status: accepted
date: 2026-12-19
tags: [agent, resolver, local-proxy, egress, proxy, connect, security]
type: decision
---

# Egress proxy CONNECT support for resolver probe and local-proxy (#354)

## Decision

- **One proxy setting, one precedence.** The opt-in proxy URL comes from
  `PHONE_ROUTER_EGRESS_PROXY`, then `egressProxyFile`, then inline
  `egressProxy`. Setting both inline and file fails validation; a non-empty
  environment value overrides configured fields and prints a credential-free
  warning. `egressProxyFile` resolves like `tokenFile` (max 4 KiB), rejects
  symlinks and non-regular files, checks the opened file, and warns when its
  permissions are wider than `0600`. Inline credentials or a wide config file
  also warn. Every CLI mode prints config warnings, `--print-config` renders
  userinfo as `[REDACTED]`, and config/dial/proxy errors never include the
  URL userinfo, credentials or `Proxy-Authorization`. Only `http`/`https`
  proxy origins without path/query/fragment are accepted.
- **Explicit bypass.** `noProxy` is read only from the config file (no
  implicit `NO_PROXY`/`no_proxy` environment read). It accepts comma-separated
  exact/suffix names (`.example`, `*.example`), optional `:port`, IPs, CIDRs
  and `*`. Loopback targets (`localhost`, `*.localhost`, `127.0.0.0/8`, `::1`)
  always bypass the proxy by default.
- **Shared fail-closed dialer.** `agent/egressproxy.Dialer` dials the proxy
  over TCP (TLS for `https://` proxies) with dual-stack Happy Eyeballs and
  bracketed IPv6 literals, sends `CONNECT host:port HTTP/1.1` with `Host` and
  optional Basic `Proxy-Authorization`, accepts any bounded `2xx` response,
  sanitizes a `407` `Proxy-Authenticate` challenge into a bounded
  credential-free error, preserves buffered tunnel bytes, clears handshake
  deadlines and delegates `CloseWrite`/`CloseRead`. Non-`2xx`, malformed,
  oversized or failed responses fail closed.
- **Resolver and local-proxy wiring.** The same dialer feeds lease probes
  (`resolve.NewProberWithDialer`), local-proxy forwarding and the resolver DoH
  client. Resolver query and local-proxy lookup budgets are 5 s. Lease
  probing is adaptive within that 5 s budget: up to 3 attempts in total, each
  attempt may use the remaining budget (capped at 5 s) so a slow
  CONNECT/TLS/HEAD succeeds instead of being cut short by an equal split,
  while fast failures still retry. Every accepted lease is probed on every
  lookup; there is no positive probe cache that could mask a dead lease.
  Failed proxies return `ErrProbeFailed`/SERVFAIL and local-proxy closes the
  client connection before forwarding any origin bytes.
- **One resolver upstream field.** `resolver.upstream` accepts either a UDP
  DNS `host:port` or an `http(s)://host[:port]/path` DoH URL (`https` unless
  the host is loopback, no userinfo/query/fragment). A DoH URL POSTs
  `application/dns-message` through the same explicit egress dialer, requires
  HTTP 200 and validates the bounded DNS response. Forwarded answers are not
  cached (upstream TTLs stay authoritative), failure logs omit query names,
  and DoH failures fail closed to SERVFAIL instead of leaking plaintext DNS.
  The former `upstreamDoH` field and UDP fallback were removed to keep one
  upstream choice.
- **Live smoke and example.** Opt-in `TestLiveEgressProxySmoke` runs only when
  `PHONE_ROUTER_LIVE_EGRESS_PROXY` is set; optional
  `PHONE_ROUTER_LIVE_EGRESS_PROXY_USER`/`_PASSWORD` keep credentials out of
  the URL string, and ambient `NO_PROXY` is ignored. CI stays hermetic.
  `config/egress-proxy.json.example` is the single config example.

## Rationale

A proxy-only VM can reach the directory over HTTPS via its environment proxy,
but resolver lease probes and local-proxy deliberately dial the endpoint lease
directly, so direct TLS fails under the sandbox. One explicit opt-in CONNECT
dialer fixes both outbound paths consistently, keeps credentials in memory
only, and avoids silently inheriting ambient proxy settings. Adaptive probing
within 5 s fits common DNS client timeouts without penalizing slow CONNECT
handshakes, and one upstream field removes ambiguous DoH/UDP fallback and
environment coupling.

## Alternatives rejected

- Silently honoring `HTTP_PROXY`/`HTTPS_PROXY` or `NO_PROXY`/`no_proxy`:
  behavior would depend on ambient shell state instead of explicit config.
- Separate direct and proxy implementations for probe and local-proxy:
  duplicates CONNECT formatting, auth and response bounds.
- Passing credentials as CLI flags or logging the proxy URL: exposes secrets
  in process listings and logs.
- SOCKS support: the observed sandbox allows HTTP CONNECT only.
- Equal-split probe attempts or a positive probe cache: slow CONNECT attempts
  timed out and cached successes could mask a dead lease.
- Separate `resolver.upstreamDoH` with UDP fallback: extra config surface and
  a silent plaintext path; one `upstream` is either UDP or DoH.

## Scope

Production code and tests: `agent/egressproxy`, `agent/config`,
`agent/resolve`, `agent/resolver`, `agent/localproxy`,
`agent/cmd/phone-router-agent`, fake CONNECT fixture; docs use case 6 with
per-step diagrams, decisions 0163/0164 and wiki. No Android app, ngrok/domain,
live phone setup, tunnel provider or public name DNS change.

## Verification

TDD red first: new `egressproxy` package tests failed with
`no non-test Go files`; config tests failed on undefined `EgressProxy` /
`EgressProxyEnv`; wiring tests failed on missing dialer/config fields.
Third-review red: `TestLoadRejectsUnknownUpstreamDoHField`,
`TestLoadAcceptsDoHUpstreamAndRejectsInvalidDoHURL`, `TestResolverForwardsPublicQueryThroughLoopbackDoH`,
`TestLeaseResolverSlowProbeUsesRemainingBudgetWithoutEqualSplit`,
`TestLeaseResolverAdaptsProbeTimeoutToContextBudget`,
`TestLocalProxyAcceptsServiceLabelOrDirectoryName`, and
`TestLoadKeepsConfigNoProxyAndIgnoresEnvironment`. Green: full
`go vet ./...` and `go test ./...`, focused config/resolve/localproxy/
resolver/egressproxy/cmd tests, wiki lint/log index, use-case SVGs, link and
CI wiring checks; full verification is recorded in PR #355.
