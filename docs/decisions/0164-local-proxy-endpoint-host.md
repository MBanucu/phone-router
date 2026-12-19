---
title: "Local-proxy sends endpoint Host header to HTTPS tunnel leases (#354)"
description: "Plain HTTP clients forwarded by local-proxy to HTTPS endpoint leases use the endpoint authority as the upstream Host header so real tunnel edges such as Pinggy route the request instead of closing it silently."
status: accepted
date: 2026-12-19
tags: [agent, local-proxy, https, host, pinggy, egress]
type: decision
---

# Local-proxy sends endpoint Host header to HTTPS tunnel leases (#354)

History: narrows the preserved Host wording of
[decision 0151](0151-go-agent-local-sni-host-proxy.md) and the loopback-only
`Host: site.dir` assertion of
[decision 0162](0162-directory-name-resolution-e2e-smoke.md) for the upstream
request only when a plain HTTP client is forwarded to an `https` endpoint
lease.

## Decision

- When `local-proxy` forwards a plain HTTP client request to an `https`
  endpoint lease (verified TLS wrapping), it replaces the single validated
  request `Host` header with the endpoint authority before writing the
  request upstream. The authority is the endpoint hostname, with `:port` only
  when non-default and IPv6 literals bracketed.
- The request line, path, other headers and body stay unchanged, and a
  request without a validated Host or with an invalid authority fails closed
  before dialing.
- Endpoint probing already sends the endpoint hostname in its HEAD request;
  TLS raw passthrough and HTTP-to-HTTP forwarding keep their existing
  behavior (decisions 0151 and 0159).

## Rationale

The PR #355 live test on a proxy-only VM found that `curl demo.dir` through
`local-proxy` got an empty reply and no local-proxy error log, while the
directory lease and a plain curl through the egress proxy worked. A live
Pinggy check showed that its edge closes the connection when the HTTP `Host`
is `demo.dir` instead of the assigned Pinggy tunnel hostname; the probe and
curl used the tunnel hostname and succeeded. `local-proxy` was forwarding the
preserved directory `Host` to the HTTPS tunnel edge, so the relay ended
cleanly with no response and no error. Sending the endpoint authority matches
the TLS SNI already used for the same connection and lets tunnel edges route
the request.

## Alternatives rejected

- Configure Pinggy `u:Host:demo.dir` on the publisher tunnel only: the
  Pinggy edge still rejects the incoming foreign `Host` before that rewrite,
  and it requires provider-specific setup.
- Keep preserving the directory Host and require a tunnel that accepts any
  Host: breaks the live Pinggy use case that this evaluation targets.
- Terminate client TLS for HTTPS clients in the local proxy: separate TLS
  naming and certificate work from decision 0158.

## Verification

Red: new `TestLocalProxyHTTPSTunnelReceivesEndpointHostHeader` failed with
`request through local proxy: Get "http://demo.dir/from-live": EOF` against an
HTTPS edge that closes foreign-Host requests. Green: the test passes with
both probe and forwarded requests carrying the endpoint Host; focused
`go test ./localproxy` passes, and a live remote Pinggy tunnel with the real
`local-proxy` binary returned `hello-origin` with HTTP 200 for
`curl -H 'Host: demo.dir' http://127.0.0.1:PORT/`.
