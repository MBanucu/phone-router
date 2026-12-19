# Use case 7 — QUIC data plane and fallback rules

Epic 14 (#405) makes QUIC the preferred data plane between the
resolver/local-proxy on device C and the publisher endpoint lease on device A,
while keeping the existing TCP/HTTPS endpoint as a bounded fallback. The
rules are recorded in
[decision 0168](../../decisions/0168-quic-data-plane-fallback.md). This use
case adds no production behavior or live changes.

Each diagram draws the running services and processes as blocks inside device
boundaries. Numbered single-headed arrows follow the flow in order and name
the message or protocol on each arrow.

## Step 1 — Publisher starts the QUIC listener and registers the candidate

![Step 1: the publisher starts its QUIC listener, loads the demo.dir certificate, requests a UDP mapping, and registers generation g with a quic:// candidate beside the TCP fallback endpoint](step-01-publisher-registers-quic-candidate.svg)

The publisher starts one QUIC v1/TLS 1.3 listener with ALPN
`phone-router-quic/1` on a loopback UDP address. The listener loads the
certificate and `0600` key for `demo.dir`; owned-domain names use the ACME
DNS-01 certificate (decision 0158) and `.dir` names use the local CA leaf and
trust bundle (decisions 0165/0166). If a UDP-capable path exists, the
publisher maps its UDP port to the listener and registers generation `g`
with the existing TCP/HTTPS `endpoint` plus one additive
`quic://host[:port]` candidate in the same generation. If no path declares
UDP support, it registers the TCP endpoint only. The directory stores the
name, generation, endpoint and candidate and still never proxies service
data.

## Step 2 — Resolver probes the QUIC lease with TCP fallback

![Step 2: the client asks the resolver, the resolver gets the lease from the directory, probes the QUIC listener with a PRQ1 PROBE stream that dials the origin, and falls back to a TCP probe only for transport failures](step-02-resolver-probes-quic-lease.svg)

The client asks the resolver for `demo.dir`. The resolver gets the current
lease from the directory and tries the returned QUIC candidate first with a
TLS 1.3 handshake, SNI `demo.dir`, ALPN `phone-router-quic/1` and a `PRQ1`
PROBE stream. The publisher validates the SNI and header name, dials the
origin loopback port and answers one status byte (`0x00` success or `0x01`
failure). A transport failure discards that QUIC candidate and tries the next
QUIC candidate or the same generation's primary TCP endpoint with the
existing `HEAD`/TCP probe rules within the 5-second budget. TLS certificate,
name or trust failures fail closed with no fallback. The resolver caches only
probed leases and answers `127.0.0.1`; all transports failing returns
SERVFAIL, while 404 and revocation still return NXDOMAIN.

## Step 3 — Local-proxy forwards client bytes over QUIC streams

![Step 3: the local-proxy resolves the lease, probes the QUIC listener, opens a PRQ1 DATA stream to the origin, and uses the existing TCP/HTTPS fallback only before client bytes are sent](step-03-local-proxy-quic-streams.svg)

The local-proxy sniffs the HTTP `Host` or TLS SNI for `demo.dir`, resolves
the full directory name at the directory, and probes the accepted lease
before forwarding any client bytes. Over QUIC it opens one bidirectional
DATA stream per client connection and sends the `PRQ1` DATA header followed
by the client's bytes. The publisher validates the header against the SNI
and configured service, dials the configured origin loopback port, and
relays bytes in both directions. No bearer token is sent to the publisher.
The TCP/HTTPS fallback path uses the primary endpoint and the existing
`upstreamHostMode` rules; it is used only before client bytes are written to
a stream. After bytes are sent, a stream or connection failure closes the
client connection and never replays the request. An HTTP CONNECT egress proxy
is TCP-only, so clients skip QUIC and use the TCP fallback through it in
`auto` mode, and fail closed in `require` mode.

## Step 4 — Rotation, fallback boundaries and fail-closed rules

![Step 4: generation n+1 QUIC listener takes new streams while generation n drains, with fallback to the same generation TCP endpoint before bytes and fail-closed boundaries for expired leases, TLS errors and post-byte failures](step-04-rotation-fallback-fail-closed.svg)

Rotation stays make-before-break and generation-fenced. The publisher starts
generation `n+1` and its QUIC listener, registers the new candidate and TCP
endpoint together, and the directory publishes the `n+1` lease. The
local-proxy stops opening new streams on generation `n`, probes `n+1`, and
opens new QUIC connections and DATA streams on `n+1`. Existing streams stay
pinned to generation `n` and drain on their original connection until close
or the existing drain/expiry boundary; no open stream moves between QUIC
connections or generations. QUIC path migration is allowed only inside one
generation for client network changes, with no 0-RTT.

`quic.mode` controls selection: `auto` (default) prefers QUIC and falls back
to the same generation's TCP endpoint for transport failures before client
bytes; `off` uses the existing TCP path; `require` never falls back and fails
closed when QUIC is unavailable. Fallback is never used for an expired,
revoked, missing or stale lookup, malformed JSON or stream header, or a TLS
certificate, name or trust failure. After any client bytes are sent, a
failure closes the connection without retry or replay. A 30-second negative
transport memory may skip QUIC after a pure UDP failure in `auto` mode, capped
by lease expiry and cleared on generation, network or configuration change;
there is no positive probe cache. Provider paths without declared UDP support
(including the current built-in providers) register TCP only.
