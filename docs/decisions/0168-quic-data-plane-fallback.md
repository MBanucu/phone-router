---
title: "QUIC data plane and fallback rules (#406)"
description: "Make QUIC the preferred data-plane transport between resolver/local-proxy and publisher endpoint leases, with an additive quic:// candidate, a raw stream protocol, TLS 1.3 certificate rules, TCP fallback only before client bytes are sent, and fail-closed security boundaries."
status: accepted
date: 2026-12-19
tags: [quic, transport, data-plane, fallback, publisher, resolver, local-proxy, tls, epic-14]
type: decision
---

# QUIC data plane and fallback rules (#406)

Epic 14 (#405) adds QUIC to the directory network and makes it the preferred
data-plane transport where a UDP path exists, while keeping the existing TCP
path as a bounded fallback. This task (#406) defines the design and fallback
rules only. It adds no production code, configuration behavior, live setup or
new tunnel provider, and it is specified for the follow-up tasks #407-#413.

## Scope and roles

- The directory on device B remains a control plane only. It continues to
  serve HTTP/HTTPS, WebSocket and SSE control traffic, stores names and
  endpoint records, and never proxies service bytes. It does not listen for
  QUIC data traffic and the Android app gains no QUIC listener, permission or
  service.
- The publisher on device A runs an optional QUIC listener next to the
  configured origin service. The listener accepts QUIC connections, verifies
  the TLS identity, validates a small stream header, and relays each stream to
  the configured origin loopback port. It never accepts an arbitrary target
  host or port.
- The resolver on device C probes the endpoint leases it receives from the
  directory and caches only probed leases. The local-proxy on device C looks
  up the lease, probes it before reading or forwarding client bytes, and
  forwards the client's bytes to the accepted lease. Both use the same QUIC
  client behavior and fallback rules.
- QUIC is a data-plane transport only. Directory registrations, lookups,
  `lease.request`/`lease.response`, heartbeats, commands, ACKs, events and
  stream-migration control remain on the existing control plane and keep their
  current framing, auth and generation rules from decisions 0156, 0157, 0159
  and 0161.

## Endpoint lease representation

- Keep the existing primary `endpoint` field unchanged as the TCP/HTTPS lease
  and fallback binding. It must remain a valid `http://`, `https://`,
  `tcp://` or `host:port` address under the existing rules, and it remains
  required for an endpoint lease in Epic 14.
- Advertise a QUIC binding as an additive entry in the existing `candidates`
  array of the same endpoint lease and generation. Its address uses the
  `quic://host[:port]` scheme, where the port defaults to UDP 443 and must be
  in 1..65535. The address has no path, query, fragment, userinfo or trailing
  dot; IPv6 hosts use brackets. The candidate `kind` stays a network path kind
  (`tunnel`, `loopback`, `lan`, `hotspot`, `usb` or `overlay`), so local QUIC
  candidates follow the same privacy filtering as other local candidates.
- A QUIC candidate is part of the same generation and expiry as the primary
  endpoint. A stale generation cannot publish, replace or renew a QUIC
  candidate, and directory expiry withdraws the candidate with the endpoint.
- The Java directory accepts `quic://host[:port]` in candidate address
  validation, and the Go agent accepts it in candidate parsing and probing.
  Existing lookup schemas, candidate field names and candidate kinds do not
  change, so older clients ignore the additive candidate unless their lookup
  path selects it. The directory update lands before publishers advertise
  QUIC candidates (#408), and client selection defaults to `auto` only after
  the client supports the candidate (#409, #410).
- The publisher registers a QUIC candidate only when its QUIC listener is
  ready and an end-to-end UDP path exists. If no UDP-capable path exists, it
  registers only the existing TCP/HTTPS endpoint and no QUIC candidate.

## QUIC transport and stream protocol

- QUIC v1 (RFC 9000) with TLS 1.3 is the transport. The only accepted ALPN
  token is `phone-router-quic/1`. The Go agent uses one pinned pure-Go QUIC
  library, `github.com/quic-go/quic-go`, with `CGO_ENABLED=0` cross-compilation
  as part of #407. The Java app adds no QUIC dependency.
- One TLS certificate names the directory name `<service>.<suffix>` and must
  be valid for the exact SNI. Owned-domain names use the ACME DNS-01 wildcard
  certificate path from decision 0158; `.dir` names use the local CA leaf and
  trust bundle from decisions 0165 and 0166. Clients verify the certificate
  chain and host name against the configured trust (public system roots or
  `.dir` bootstrap-pinned trust bundle). Certificate errors, expired
  certificates, name mismatches and missing trust are fail-closed; there is
  no insecure skip-verify and no trust-on-first-use.
- The publisher's listener binds UDP on loopback by default and accepts only
  configured directory names served by that publisher. A direct LAN or
  overlay candidate may use an explicitly configured private-interface bind;
  wildcard and public binds are rejected unless a later task explicitly
  defines them. The listener enforces bounded handshakes, a configurable idle
  timeout (default 30 seconds, bounded 5..300 seconds) and at most 64
  concurrent streams per connection. 0-RTT is disabled for the data plane.
- Each bidirectional stream starts with a small binary header: 4 ASCII bytes
  `PRQ1`, one type byte (`0x01` for DATA and `0x02` for PROBE), a 2-byte
  big-endian service-name length in `1..255`, and that many bytes of the
  lowercase directory name. The header is at most 262 bytes. The publisher
  requires the header name, the TLS SNI and one of its configured directory
  names to match; any mismatch, unknown type, wrong magic, wrong length or
  oversized header resets the stream fail-closed.
- For a PROBE stream, the publisher dials the configured origin loopback port
  and returns one status byte (`0x00` when the TCP connection is accepted and
  `0x01` when it fails) before closing the stream. This verifies QUIC, TLS,
  ALPN, SNI, stream routing and origin reachability without sending client
  data. For a DATA stream, after the header the client sends opaque bytes and
  the publisher relays them unchanged to the origin TCP connection in both
  directions, preserving half-closes and closing the origin connection on
  stream reset or cancellation.
- No bearer token is sent to the publisher. The endpoint lease is the data
  capability, with TLS identity and generation fencing, as on the existing
  direct tunnel path. The publisher never logs stream bytes or client
  payloads.
- The local-proxy reuses at most one probed QUIC connection per service,
  generation and endpoint and multiplexes client connections as separate
  DATA streams. Before forwarding any client bytes for a new connection, it
  performs a fresh PROBE on the connection (or opens a new connection and
  probes it); there is no positive probe cache. Old-generation connections are
  used only while that generation is selectable and are never used to open
  streams for a newer generation.

## Selection and fallback rules

- Client configuration has `quic.mode` with values `auto` (default), `off`
  and `require`. `auto` prefers a usable QUIC candidate and falls back to the
  primary TCP endpoint for the same lookup when QUIC is unavailable.
  `off` preserves the existing TCP/HTTPS behavior and ignores QUIC
  candidates. `require` accepts only QUIC and fails closed when QUIC cannot be
  used.
- In `auto`, selection tries the returned QUIC candidates first in their
  existing candidate order and probes each one with a PROBE stream. A
  transport failure (no route, blocked or timed-out UDP, connection refused,
  handshake timeout, unsupported QUIC version or ALPN, server busy, stream
  reset during PROBE, or PROBE status `0x01`) discards that candidate and
  tries the next QUIC candidate or the primary TCP endpoint with the existing
  HTTP `HEAD`/TCP probe rules.
- Fallback to TCP is allowed only before any client bytes are sent to an
  endpoint. Once client bytes have been written to a QUIC DATA stream, a
  stream or connection failure closes that client connection; the proxy never
  replays the request on TCP or another lease. New connections may use the
  normal selection path again.
- A bounded negative QUIC transport memory of 30 seconds per service,
  generation and QUIC address may skip QUIC after a pure UDP/transport
  failure in `auto`, capped by lease expiry and cleared on generation change,
  network change or configuration change. It is never used in `require` mode
  and is not a positive health cache. `off` and `auto` keep the existing
  failure-repeat rules from decision 0159 (up to three attempts within the
  5-second budget).
- These conditions never fall back and always fail closed: expired, revoked,
  missing or 404 lookup; stale or mismatched generation; malformed or
  truncated lookup JSON; invalid stream header or protocol violation; and TLS
  certificate, host-name, expiry or trust-anchor failure. A TLS or trust
  failure on a QUIC candidate does not downgrade to TCP in `auto` or
  `require`; the request fails closed.
- Resolver local DNS keeps its cache behavior: it probes a lease before
  caching it, prefers QUIC with the same `auto` fallback, and answers
  `127.0.0.1` with the existing TTL rules. If all transports fail it returns
  SERVFAIL; 404 and revocation still remove the cache and return NXDOMAIN.
  `resolve <service> --probe --json` reports the candidate kind, address and
  outcome without leaking tokens.
- Local-proxy keeps its existing sniffing and validation rules. A TCP fallback
  uses the primary endpoint and the existing `upstreamHostMode` behavior,
  including the Pinggy HTTPS `endpoint` Host rule from decision 0164. QUIC
  streams carry client bytes unchanged to the publisher's origin port;
  `upstreamHostMode` applies only to HTTP(S) tunnel edges on the TCP fallback.

## Rotation and stream migration

- Rotation remains make-before-break and generation-fenced as in decision
  0161. For generation `n+1`, the publisher starts a new QUIC listener or a
  new UDP mapping for that generation, registers the new QUIC candidate and
  primary TCP endpoint together, and keeps generation `n` serving existing
  streams.
- After the directory publishes `n+1`, the local-proxy stops opening streams
  on generation `n`, probes `n+1`, and opens new QUIC connections and DATA
  streams on `n+1`. Existing streams stay pinned to the QUIC connection and
  generation they opened on; no open stream is moved between QUIC
  connections, ports or generations.
- Generation `n` drains until its streams close or the existing rotation
  drain/expiry boundary applies, then the publisher stops its old listener
  and the old connection can close. An expired or retired generation fails
  closed. QUIC path migration inside one generation is allowed for client
  network changes (NAT rebinding or interface change) with the same server
  address and generation, but it never changes the lease generation.
- If the `n+1` QUIC probe fails, `auto` may fall back to the `n+1` TCP
  endpoint for that lookup; it does not mix the `n+1` generation with an `n`
  endpoint. Resolver DNS keeps the existing rule of serving an unexpired old
  generation only while a replacement probe fails. All-failed new attempts
  and `require` mode fail closed.

## Providers, UDP paths and egress proxy

- QUIC needs an end-to-end UDP path from the client host to the publisher's
  QUIC listener. A tunnel provider or direct path may advertise a QUIC
  candidate only when its capability record explicitly includes UDP and it
  actually maps UDP to the publisher listener. The built-in providers
  (`cloudflare-quick`, `pinggy`, `localhost-run`, `serveo`, `zrok`,
  `tailscale-serve`, `ngrok-direct`) do not declare UDP support today and
  therefore keep registering TCP/HTTPS endpoints only; the design does not
  claim UDP support for them and does not add a new provider in this task.
- A provider that cannot carry UDP must never wrap QUIC inside TCP or claim a
  QUIC candidate. `tailscale-serve` remains HTTP/TCP only; a direct tailnet
  or LAN address may be used as an `overlay`/`lan` candidate only when the
  publisher listener is explicitly reachable on that private address and the
  candidate privacy rules allow it.
- The opt-in egress proxy from decision 0163 is an HTTP CONNECT proxy and
  carries TCP only. When an egress proxy is configured, clients skip QUIC (no
  direct UDP bypass of the configured proxy) and use the TCP fallback through
  the proxy in `auto` and `off`; `require` fails closed. A future UDP-capable
  egress path is out of scope for this design.
- Provider selection, rotation and tunnel supervision stay directory-owned and
  unchanged. The publisher registers a QUIC candidate only after its UDP
  mapping succeeds, and removes the candidate when that path dies, keeping
  the existing failure/rotation rules.

## Configuration and NixOS module

- Add an optional `quic` configuration block to the Go agent. Client roles
  (resolver and local-proxy) read `quic.mode` (`auto` default, `off`,
  `require`). Publisher roles enable QUIC with an explicit loopback UDP
  `quic.listen` address plus certificate and key file paths; the key file is
  mode `0600`, outside the repository and config printouts contain paths only,
  never key material. Exact field names and any per-service certificate
  arrangement are finalized by #412, following the semantics here.
- Enabling publisher QUIC with a missing, mismatched or expired certificate
  fails closed for QUIC: the publisher does not advertise a QUIC candidate or
  serve that candidate, and logs a token-free error. Existing TCP endpoint
  service continues unless the operator configured `require` on the client.
- The NixOS module exposes the same `quic.mode`, `quic.listen`, certificate
  path and key path options for the agent, resolver and local-proxy services,
  writes only the JSON paths with mode `0600`, and opens no public inbound UDP
  firewall port by default. No systemd service names or unit types change.
- The existing `--print-config` redaction and strict unknown-field validation
  apply to the new block. No secret, private key or client token is ever
  printed or sent to the directory.

## Implementation split

- #407 adds the pinned Go QUIC dependency, build integration and stream
  protocol primitives; it does not change live behavior.
- #408 adds the publisher QUIC listener, TLS certificate loading, UDP-capable
  path selection and registration of additive `quic://` candidates.
- #409 adds the resolver QUIC client, PROBE/DATA stream handling, fallback
  selection, negative transport memory and probe reporting.
- #410 wires local-proxy QUIC preference and TCP fallback, including
  pre-byte probe and fail-closed post-byte behavior.
- #411 implements make-before-break QUIC rotation, old-generation drain and
  stream pinning.
- #412 adds config, strict validation, `--print-config` redaction and NixOS
  module options.
- #413 verifies `demo.dir` live over loopback with a real publisher QUIC
  listener and local-proxy/resolver clients.

## Rationale

QUIC removes head-of-line blocking between concurrent proxied connections,
reduces connection setup cost on lossy mobile paths and allows path migration
within one generation. Making it an additive candidate keeps the existing
HTTP(S)/TCP endpoint as a same-generation fallback for providers and networks
without UDP, without changing the directory's control-plane role or its
generation fencing. Probing the actual endpoint with a PROBE stream before
client bytes preserves the fail-closed contract of decisions 0159 and 0164,
and the strict TLS/trust rules prevent a transport downgrade from masking a
certificate or revocation failure. Keeping the stream protocol tiny and
header-checked avoids arbitrary forwarding and lets Go and Java tests exercise
the same wire format.

## Alternatives rejected

- Making QUIC the only endpoint field and replacing `endpoint`: breaks older
  resolvers and removes the TCP fallback required for providers and UDP-blocked
  networks.
- Using HTTP/3 or WebTransport for the proxy data plane: adds an HTTP framing
  layer and server surface to a byte relay that only needs bidirectional
  streams, and does not fit raw TLS passthrough or TCP/SSH-style streams.
- Using QUIC for directory control plane traffic (`/_agent`, `/_events`,
  lookups): the directory already works over HTTPS/WSS/TCP, and control-plane
  migration would add a second server on the phone without helping the service
  data path.
- Falling back to TCP after a TLS certificate or trust failure: would turn a
  security failure into a silent downgrade and hide revocation or misissuance.
- Replaying or migrating open streams to another generation after a failure:
  the proxy has no application state to replay and replay could duplicate
  non-idempotent requests; streams stay pinned to their connection and
  generation.
- Treating HTTP CONNECT egress proxy as a UDP path or bypassing it for QUIC:
  CONNECT is TCP-only, and an explicit egress proxy configuration must not be
  bypassed.
- Advertising QUIC through a provider that does not declare UDP support:
  would send clients to an unreachable candidate and hide provider gaps.
- Enabling 0-RTT by default: replay risk for non-idempotent HTTP requests is
  not worth the one-round-trip saving for a local proxy.

## Verification

Docs-only change. The deterministic checks are
`python3 scripts/use_case_svgs.py`, `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`,
`python3 -I _tools/index.py docs/decisions`,
`python3 -I _tools/links.py`, `python3 scripts/ci_wiring_check.py` and
`./scripts/verify-ci-gates.sh`. No production code or testable behavior
changed, so the `no-test-required` label applies. Follow-up tasks #407-#413
own code tests and the live `demo.dir` verification.
