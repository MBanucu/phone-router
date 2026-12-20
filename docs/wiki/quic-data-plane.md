# QUIC data plane and fallback rules

Epic 14 (#405) makes QUIC the preferred data-plane transport between the
resolver/local-proxy on device C and the publisher endpoint lease on device A,
with the existing TCP/HTTPS endpoint kept as a bounded fallback. Issue #406
defines the design and fallback rules in
[decision 0168](../decisions/0168-quic-data-plane-fallback.md); design only,
with implementation split across #407-#413. The flow is
[use case 7](../use-cases/07-quic-data-plane/README.md).

## Roles and lease format

- The directory on device B remains a control plane only. It never proxies
  service bytes, adds no QUIC listener and keeps its HTTP/HTTPS/WSS/SSE
  control protocol and generation fencing.
- The publisher on device A runs an optional QUIC v1/TLS 1.3 listener with
  ALPN `phone-router-quic/1` next to its origin. The TLS certificate names
  `<service>.<suffix>`: owned-domain ACME from decision 0158, or `.dir` local
  CA leaf plus trust bundle from decisions 0165 and 0166. The listener relays
  streams only to the configured origin loopback port.
- A QUIC lease is an additive `candidates` entry on the existing endpoint
  record and generation: `quic://host[:port]` with the existing candidate
  path kind (`tunnel`, `loopback`, `lan`, `hotspot`, `usb` or `overlay`).
  Port defaults to UDP 443; the address has no path, query, fragment or
  userinfo. Local kinds keep the existing privacy filtering. The primary
  `endpoint` stays the required TCP/HTTPS fallback binding.
- The publisher advertises a QUIC candidate only when its listener is ready
  and a UDP-capable path exists; otherwise it registers the TCP endpoint
  only. Existing providers do not declare UDP support today.

## Stream protocol

Each bidirectional QUIC stream starts with a 262-byte-maximum binary header:
4 ASCII bytes `PRQ1`, a type byte (`0x01` DATA or `0x02` PROBE), a 2-byte
big-endian service-name length in `1..255`, and the lowercase directory name.
The publisher requires the header name, TLS SNI and configured directory name
to match; bad magic, type, length, header or name fails the stream closed.

A PROBE stream asks the publisher to dial the configured origin loopback port
and returns one status byte (`0x00` established, `0x01` failed). A DATA
stream then carries opaque client bytes in both directions, preserving
half-closes and closing the origin connection on reset or cancellation. No
bearer token is sent to the publisher. 0-RTT is disabled. The local-proxy may
reuse one probed QUIC connection per service/generation/endpoint and
multiplex client connections as separate streams, but it still sends a fresh
PROBE before forwarding any bytes for each new client connection.

## Fallback rules

`quic.mode` is `auto` (default), `off` or `require` for resolver and
local-proxy. In `auto`, QUIC candidates are probed first in returned candidate
order; transport failures (UDP blocked, timeout, refused, handshake/ALPN
failure, stream reset on PROBE or PROBE status `0x01`) try the next QUIC
candidate, then the primary TCP/HTTPS endpoint with the existing probe rules.
A 30-second bounded negative transport memory per service/generation/address
may skip QUIC after a pure UDP failure, capped by lease expiry and cleared on
generation/network/config change; it is not a positive probe cache.

Fallback to TCP is allowed only before any client bytes are sent. After bytes
are sent to a DATA stream, a failure closes that client connection and never
replays the request. Expired/revoked/missing lookups, stale generations,
malformed lookups or headers, and TLS certificate/name/trust failures fail
closed with no fallback. `require` never falls back; `off` ignores QUIC.
Resolver local DNS keeps its probed-lease cache and SERVFAIL/NXDOMAIN rules.
A configured HTTP CONNECT egress proxy (decisions 0163/0164) is TCP-only:
clients skip QUIC, use TCP through the proxy in `auto`/`off`, and fail closed
in `require`; no direct UDP bypass is allowed.

## Rotation and providers

Rotation is make-before-break and generation-fenced (decision 0161). New
streams and connections use generation `n+1`; existing streams remain pinned
to their generation `n` QUIC connection and drain until close or the existing
drain/expiry boundary. No open stream moves between connections or
generations. QUIC path migration inside one generation is allowed for client
network changes, with no 0-RTT. Provider selection stays directory-owned;
only a path whose capability explicitly includes UDP may carry a QUIC
candidate, and `tailscale-serve` and the other current providers remain
HTTP/TCP only.

## Configuration and follow-ups

The optional `quic` block carries client `mode` and publisher loopback
`listen`, certificate and key paths (key mode `0600`, no inline key material).
The NixOS module exposes the same options, writes paths only and opens no
public UDP firewall port by default. `--print-config` keeps redacting tokens
and secrets. Follow-up tasks are #407 (Go QUIC dependency/build), #408
(publisher QUIC lease), #409 (resolver QUIC client/stream forwarding), #410
(local-proxy QUIC default with TCP fallback), #411 (QUIC migration across
lease rotation), #412 (config and NixOS options) and #413 (live `demo.dir`
verification).

## Implementation progress

- #409 adds Go `agent/quicclient`: the resolver-side QUIC v1/TLS 1.3 client that dials and reuses QUIC connections, validates TLS identity and ALPN, sends PRQ1 PROBE/DATA stream headers, reports PROBE status, relays opaque bytes in both directions with half-close preservation, and provides QUIC candidate selection helpers (`QUICCandidates`, `FirstQUICCandidate`, `QUICAddress`), `ModeAllowsQUIC` for `auto`/`off`/`require` with egress-proxy handling, and bounded 30-second negative transport memory (`NegativeMemory`) keyed by service/generation/address and capped by lease expiry. Updated `scripts/verify-quic-build.sh` to test and cross-compile the package. Tests cover negative memory, mode gating, candidate parsing and address conversion.
- #407 adds the pinned dependency `github.com/quic-go/quic-go v0.54.1` (the
  newest release that requires Go 1.23, matching `agent/go.mod`) and keeps
  `CGO_ENABLED=0` cross-compilation for linux amd64/arm64 working. It adds
  `agent/quicstream` for the bounded PRQ1 header (DATA `0x01` / PROBE `0x02`,
  1..255-byte lowercase directory name, 262-byte maximum, fail-closed decode)
  and one-byte PROBE status (`0x00` established / `0x01` failed), and
  `agent/quictransport` for the shared QUIC v1 config: ALPN
  `phone-router-quic/1`, idle timeout 5..300 s (default 30 s), at most 64
  bidirectional streams, and 0-RTT, datagrams and unidirectional streams
  disabled. `scripts/verify-quic-build.sh` gates the pinned dependency and
  cross-compiled builds in the CI local shard. No live listener, client or
  config behavior changes; #408-#413 remain.
- #412 adds the optional agent `quic` configuration block (`mode`
  auto/off/require, publisher `listen` plus `certFile`/`keyFile`) with strict
  validation and `--print-config` redaction, plus matching NixOS
  `services.phone-router-agent.quic` options serialized into agent.json.
- #413 adds deterministic live verification for the publisher QUIC listener
  with `demo.dir`: `scripts/verify-quic-live.sh` runs
  `TestQuicLiveVerifyDemoDir` in `agent/quicpublisher`, which generates a
  local certificate, starts the publisher on loopback UDP, connects a QUIC
  v1/TLS 1.3 client with SNI `demo.dir` and ALPN `phone-router-quic/1`,
  proves PRQ1 PROBE (status `0x00`) and DATA relay (`echo:hello`), proves
  fail-closed handling of an unknown service name, and checks TLS 1.3. Wired
  into the CI `verify (local)` shard. No production behavior, phone, tunnel or
  directory is changed.
- #410 makes the local-proxy QUIC the default transport with TCP fallback:
  `agent/localproxy` gains `Config.QuicMode` (`auto` default, `off`,
  `require`), `QuicProbeTimeout`, `QuicDialTimeout` and `QuicIdleTimeout`;
  `NewServer` builds a `quicclient.Client` unless the mode is `off`;
  `resolveTarget` returns the lookup once so target parsing and QUIC
  candidate detection share it; `forwardHTTP`/`forwardTLS` try each QUIC
  candidate in order via the client `ForwardAddress` (with a prefix-replay
  wrapper) and fall back to TCP only in `auto` mode; `require` never
  falls back; a configured egress proxy keeps QUIC skipped (TCP-only)
  and `require` fails closed. Adds `agent/localproxy/quic_fallback_test.go`
  (TCP fallback when the QUIC dial fails, mode `off` ignoring QUIC,
  require mode failing without QUIC, no QUIC candidates using TCP) and
  the `agent/quicclient` client package with its pure unit tests.
