---
title: "Local-proxy sends endpoint Host header to HTTPS tunnel leases (#354)"
description: "Opt-in per-service rewriteHost config (or global --rewrite-host CLI override) makes local-proxy send the endpoint authority as upstream Host for plain HTTP to HTTPS tunnel leases, preserving virtual-host origins by default while normalizing absolute-form and handling HTTP/1.0/no-Host edge cases."
status: accepted
date: 2026-12-19
tags: [agent, local-proxy, https, host, pinggy, egress]
type: decision
---

# Local-proxy sends endpoint Host header to HTTPS tunnel leases (#354)

History: narrows the preserved Host wording of
[decision 0151](0151-go-agent-local-sni-host-proxy.md) and the loopback-only
`Host: site.dir` assertion of
[decision 0162](0162-directory-name-resolution-e2e-smoke.md) only when the
explicit `--rewrite-host` opt-in is enabled for a plain HTTP client forwarded
to an `https` endpoint lease. Review follow-up made the rewrite opt-in after
it broke virtual-host origins, and added edge-case handling for HTTP/1.0,
missing Host and absolute-form request targets.

## Decision

- Default behavior preserves the client `Host` header (including for plain
  HTTP to HTTPS leases) so virtual-host origins keep working. Setting
  per-service `rewriteHost: true` in the agent config (`config.Service`) or
  passing the global `--rewrite-host` CLI override
  (`localproxy.Config.RewriteHost`) opts in to replacing the single validated
  request `Host` header with the endpoint authority before writing the
  request upstream for HTTP-to-HTTPS forwarding. The authority is the
  endpoint hostname, with `:port` only when non-default and IPv6 literals
  bracketed.
- Absolute-form request targets (`http://name/path`) are converted to
  origin-form and may supply the directory name only when they agree with a
  present `Host` header; HTTP/1.0 with a Host header works, while any request
  without a host (or with duplicate/mismatched Host headers) fails closed
  before dialing. A request with an invalid authority fails closed.
- Path, other headers and body stay unchanged; endpoint probing already sends
  the endpoint hostname in its HEAD request, and TLS raw passthrough and
  HTTP-to-HTTP forwarding keep their existing behavior (decisions 0151 and
  0159).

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
- Rewrite Host unconditionally: breaks virtual-host origins; the feature is
  now explicit per-service `rewriteHost` opt-in (with global `--rewrite-host`
  override) for tunnel edges such as Pinggy.
- Keep preserving the directory Host and require a tunnel that accepts any
  Host: breaks the live Pinggy use case that this evaluation targets; the
  opt-in covers it without changing the default.
- Terminate client TLS for HTTPS clients in the local proxy: separate TLS
  naming and certificate work from decision 0158.

## Verification

Red: new `TestLocalProxyHTTPSTunnelReceivesEndpointHostHeader` failed with
`request through local proxy: Get "http://demo.dir/from-live": EOF` against an
HTTPS edge that closes foreign-Host requests. Review follow-up red:
`TestLocalProxyPreservesVirtualHostByDefault` got the rewritten Host, and
`TestLocalProxyHTTPSSupportsAbsoluteFormAndHTTP10` failed on absolute-form and
HTTP/1.0 handling. Green: the rewrite test passes with `RewriteHost: true`,
the default test preserves `demo.dir` for a virtual-host origin, HTTP/1.0
with Host and absolute-form requests reach the origin as origin-form with the
endpoint Host, and no-Host HTTP/1.0 fails closed. Focused
`go test ./localproxy` passes, and a live remote Pinggy tunnel with the real
`local-proxy` binary returned `hello-origin` with HTTP 200 for
`curl -H 'Host: demo.dir' http://127.0.0.1:PORT/` when `--rewrite-host` was
used during evaluation. Review follow-up moved the opt-in into per-service
config (`rewriteHost`); test
`TestLocalProxyPerServiceRewriteHostConfig` verifies a rewritten service and a
preserved virtual-host service share one proxy.
