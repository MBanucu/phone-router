---
title: "Go agent SNI/Host local proxy to endpoint lease (#330)"
description: "Add a loopback local proxy mode to the Go agent that routes TLS SNI or HTTP Host directory names to the current endpoint lease, forwarding bytes directly and failing closed on malformed, unknown or expired targets."
status: accepted
date: 2026-12-19
tags: [agent, go, local-proxy, sni, host, endpoint-lease]
type: decision
---

# Go agent SNI/Host local proxy to endpoint lease (#330)

History: directory lookup name semantics were clarified in
[decision 0160](0162-directory-name-resolution-e2e-smoke.md): the proxy
allowlists the configured service after stripping an optional suffix but
looks up the full normalized directory name.

## Decision

- Add `agent/localproxy`, a loopback-only proxy server that peeks the first
  bytes of each connection and routes by TLS ClientHello SNI or a single
  HTTP/1.x `Host` header.
- Add `phone-router-agent local-proxy --listen 127.0.0.1:PORT [--suffix .dir]`
  wired to the validated agent config, `resolve.Client` and configured service
  names. The listen address must be loopback (or `localhost`).
- Host mapping is fail-closed: normalize case, a trailing dot and an optional
  port; optionally strip an explicit suffix (for example `.dir`); the
  remaining directory name must be a valid service name already configured on
  the agent. Unknown hosts are closed without contacting the directory.
- For an accepted host, fetch `/_resolve/<service>` with the existing bearer
  token, require the lookup service to match its request, reject expired
  leases, and require the endpoint lease to be an `http(s)` origin URL with no
  credentials, path, query or fragment. Only the current endpoint lease is
  used, never `fallback` or candidates.
- Forward data directly without proxying through the directory:
  - TLS client to an `https` endpoint: raw byte passthrough after reading the
    ClientHello, so the client's TLS session continues end to end.
  - Plain HTTP client to an `http` endpoint: raw forwarding preserving the
    original request bytes (including `Host`).
  - Plain HTTP client to an `https` endpoint: complete TLS to the endpoint
    hostname with certificate verification (system roots by default), then
    forward the preserved HTTP/1.x bytes.
  - TLS client to an `http` endpoint, malformed TLS/HTTP, missing or duplicate
    `Host`, TLS without SNI, CONNECT/absolute-form requests and oversized or
    truncated heads fail closed by closing the connection.
- Enforce bounded I/O and lifecycle: 5 s sniff/lookup/dial defaults, 64 active
  connections by default, half-close propagation, cancellation closes the
  listener and active connections, and parser panics are contained per
  connection. No bearer token is forwarded to endpoints or written to logs.
- TLS naming/certificate termination for `https://<directory-name>` remains a
  separate following task; this proxy does not issue certificates or terminate
  client TLS.

## Rationale

The directory is control plane only and clients on the resolver host need a
stable local endpoint that follows the current endpoint lease. Routing by SNI
or HTTP Host matches conventional browser/HTTP client behavior without
changing DNS or client configuration, while strict validation and expiry
checks keep the proxy from dialing unknown services or stale leases.

## Alternatives rejected

- Store endpoint leases on the directory and proxy service data through B:
  violates the control-plane-only directory contract and adds bandwidth/quota
  cost.
- Terminate client TLS locally with a generated CA now: changes trust-store
  and certificate lifecycle scope, which belongs to the separate TLS naming
  task.
- Route by arbitrary host suffix without a configured service allowlist:
  allows hostile Host/SNI headers to enumerate or reach unrelated services.
