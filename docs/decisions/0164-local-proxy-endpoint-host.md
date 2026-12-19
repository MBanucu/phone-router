---
title: "Local-proxy sends endpoint Host header to HTTPS tunnel leases (#354)"
description: "Opt-in per-service upstreamHostMode selects preserve (default) or endpoint Host for plain HTTP to HTTPS tunnel leases, while accepting both service label and full directory name identities and normalizing the suffix."
status: accepted
date: 2026-12-19
tags: [agent, local-proxy, https, host, pinggy, egress]
type: decision
---

# Local-proxy sends endpoint Host header to HTTPS tunnel leases (#354)

History: narrows the preserved Host wording of
[decision 0151](0151-go-agent-local-sni-host-proxy.md) and the loopback-only
`Host: site.dir` assertion of
[decision 0162](0162-directory-name-resolution-e2e-smoke.md) only when
`upstreamHostMode: "endpoint"` is enabled for a plain HTTP client forwarded to
an `https` endpoint lease. The earlier per-service `rewriteHost` boolean was
replaced by `upstreamHostMode` before merge and is rejected as an unknown
field.

## Decision

- **Per-service Host policy only.** Default behavior (`preserve`, also when
  omitted) preserves the client `Host` header (including plain HTTP to HTTPS
  leases) so virtual-host origins keep working. Setting
  `"upstreamHostMode": "endpoint"` on a configured service opts in to
  replacing the single validated request `Host` header with the endpoint
  authority before writing the request upstream for HTTP-to-HTTPS forwarding.
  The authority is the endpoint hostname, with `:port` only when non-default
  and IPv6 literals bracketed. There is no global CLI flag; unknown modes and
  the removed `rewriteHost` field fail config validation closed.
- **Request-shape handling.** Absolute-form request targets
  (`http://name/path`) convert to origin-form and may supply the directory
  name only when they agree with a present `Host` header; HTTP/1.0 with a
  `Host` header works, while any request without a host (or with
  duplicate/mismatched `Host` headers) fails closed before dialing. Path,
  other headers and body stay unchanged; HTTP-to-HTTP forwarding and TLS raw
  passthrough keep their existing behavior (decisions 0151 and 0159).
- **Service identity and suffix normalization.** Local-proxy `services` entries
  accept either the service label (`demo`) or the full directory name
  (`demo.dir`). Both normalize to the same label against the configured
  suffix; the canonical form is the service label `demo` with the shared
  suffix in `resolver.suffix` (or `--suffix .dir`). The suffix accepts `dir`
  or `.dir` (case-insensitive, leading/trailing dots trimmed) and normalizes
  to `.dir`. When `--suffix` is omitted, local-proxy uses `resolver.suffix`
  from the config. Per-service `upstreamHostMode` uses the same normalized
  identity.

## Rationale

The PR #355 live test on a proxy-only VM found that `curl demo.dir` through
`local-proxy` got an empty reply and no local-proxy error log, while the
directory lease and a plain curl through the egress proxy worked. A live
Pinggy check showed its edge closes the connection when the HTTP `Host` is
`demo.dir` instead of the assigned Pinggy tunnel hostname; the probe and curl
used the tunnel hostname and succeeded. `local-proxy` was forwarding the
preserved directory `Host` to the HTTPS tunnel edge, so the relay ended
cleanly with no response and no error. Sending the endpoint authority matches
the TLS SNI already used for the same connection and lets tunnel edges route
the request. Operators also name the publisher service `demo.dir` while the
resolver config names it `demo`; accepting both with suffix normalization
removes that setup ambiguity without changing directory lookups.

## Alternatives rejected

- Configure Pinggy `u:Host:demo.dir` on the publisher tunnel only: the Pinggy
  edge still rejects the incoming foreign `Host` before that rewrite, and it
  requires provider-specific setup.
- Rewrite Host unconditionally or keep a global CLI override: breaks
  virtual-host origins and duplicates config surface; per-service
  `upstreamHostMode` is explicit and discoverable.
- Keep preserving the directory Host and require a tunnel that accepts any
  Host: breaks the live Pinggy use case this evaluation targets.
- Require one spelling for `services` names or a leading-dot suffix: rejects
  working publisher/resolver configs and creates setup confusion.
- Terminate client TLS for HTTPS clients in local proxy: separate TLS naming
  and certificate work from decision 0158.

## Verification

Red: `TestLocalProxyHTTPSTunnelReceivesEndpointHostHeader` failed with
`request through local proxy: Get "http://demo.dir/from-live": EOF` against an
HTTPS edge that closes foreign-Host requests; Host mode edge tests failed on
absolute-form/HTTP/1.0 handling; `TestLocalProxyAcceptsServiceLabelOrDirectoryName`
and `TestPerServiceEndpointHostModeNormalizesDirectoryNameIdentity` failed
before normalization. Green: the endpoint mode test passes with per-service
`upstreamHostMode`, the default test preserves `demo.dir` for a virtual-host
origin, HTTP/1.0 with Host and absolute-form requests reach the origin as
origin-form with the endpoint Host, no-Host HTTP/1.0 fails closed, unknown
modes and the removed `rewriteHost` field fail config validation closed, and
both `demo` and `demo.dir` configs route to the same service identity in
`go test ./localproxy` and `go test ./cmd/phone-router-agent`.
