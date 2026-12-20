# Resolver agent mode and local DNS

The Go agent's `resolver` mode is the device C role from the architecture
space (decision 0152, issue #329): a thin local DNS server that resolves
`<service>.<suffix>` directory names by looking up the full directory name
through the directory's `/_resolve` control plane and forwards everything
else upstream. It does not proxy service traffic or own lease policy.

## Config and CLI

`phone-router-agent --config FILE resolver` requires an optional `resolver`
block in the agent config (resolver-only configs may omit `services`; live
and daemon modes still require them):

- `listen`: required loopback `host:port` (wildcard/public hosts rejected).
- `suffix`: required directory suffix such as `dir` for development or an
  owned domain `D` in production; normalized lowercase, leading/trailing dots
  removed. TLS naming uses one owned domain for `<service>.<D>` and
  `registrar.<D>` with ACME DNS-01 wildcard certificates (decision 0158);
  `.dir` local-CA TLS uses the signed directory trust bundle and bootstrap
  pins (Epic 11, decision 0165, [trust-bundle](trust-bundle.md)).
- `upstream`: required single upstream for non-directory names: either a
  UDP DNS `host:port` or an `http(s)://host[:port]/path` DoH URL (see
  below). The removed `upstreamDoH` field is rejected by strict config
  parsing.
- `answer`: optional IP, default `127.0.0.1`; the IP returned for directory
  names (the handoff point for the local SNI/Host proxy, #330).

Startup logs `resolver listening addr=... suffix=... upstream=... answer=...`
without tokens; config validation and `--print-config` redaction cover the
new block. Example: `config/resolver.json.example`.

## DNS behavior

- `<service>.<suffix>` A answers the configured IPv4 answer IP, AAAA answers
  an IPv6 answer or NOERROR/NODATA for the other family; TTL is bounded by
  the remaining lookup `expiresAt` and 30 s. The lookup uses the full
  lowercase directory name (`<service>.<suffix>`) at
  `GET /_resolve/<directory-name>`, after validating the service prefix
  (decision 0162, #341).
- Names outside the suffix are forwarded to the single `upstream` over UDP
  or DoH with a 2 s timeout and response ID/QR validation; upstream failure
  returns SERVFAIL (see the next section).
- Owned names with invalid service identifiers or directory 404 return
  NXDOMAIN and are never forwarded; non-IN classes get REFUSED; unsupported
  opcodes get NOTIMP; malformed packets get FORMERR or are dropped.
- UDP listener is loopback-only; at most 64 packet handlers run concurrently
  (drop on overflow); packet buffer is 4096 bytes with 255-byte name and
  20-pointer-jump parse bounds, and per-packet panics are recovered.
- DNS wire parsing/encoding, error replies, upstream response validation and
  TCP framing live in the shared `agent/dnswire` codec (decision 0154, #335)
  used by both `agent/resolver` and `agent/registrar`: queries must be
  single-question with bounded backward-only compression pointers and no
  control/NUL/dot bytes in labels, responses re-encode the canonical
  question with validated A/AAAA answers, malformed packets get header-only
  FORMERR or are dropped, and upstream replies are accepted only when the ID,
  QR bit, full section bounds and exact packet length are valid.

## Upstream migration, DoH and failure behavior

Migration (#354, PR #358): one `resolver.upstream` field selects the
upstream mode. Set it to a DoH URL to use DNS-over-HTTPS, or to
`host:port` to keep plaintext UDP. The former `upstreamDoH` field is removed:
configs that still contain it fail to load, and there is no UDP fallback
from DoH or DoH fallback from UDP. A DoH URL is validated at load: at most
2048 characters, `https` (plain `http` only for loopback hosts), a host,
no userinfo, query, fragment, whitespace or control characters, and a path
other than empty or `/`; scheme and host are normalized lowercase and the
escaped path is preserved. `config/resolver.json.example` shows UDP and
`config/egress-proxy.json.example` shows a DoH URL.

DoH forwarding POSTs the DNS wire query with
`Content-Type: application/dns-message` and `Accept: application/dns-message`
to the configured URL within the 2 s forward timeout. It uses the shared
opt-in egress dialer when an egress proxy is configured (direct otherwise),
uses no environment HTTP proxy, disables keep-alives, and requires TLS 1.2
or newer with system roots.

Exact failure behavior: DoH succeeds only on HTTP 200 with a response of at
most 4096 bytes that passes `dnswire` validation (matching ID, QR bit,
section bounds and exact length). Non-200 status, transport, TLS or timeout
errors, oversized bodies and invalid responses all fail closed: the client
gets SERVFAIL, no plaintext UDP retry happens, and one warning is logged
with the error but without the query name. The UDP path still validates the
reply ID/QR and returns SERVFAIL on any error.

Privacy and caching: forwarded queries keep query names out of warnings;
with DoH configured, the query leaves only as an encrypted POST through the
egress path (the UDP path remains a direct plaintext dial). The resolver
does not cache forwarded answers for either UDP or DoH, so every
non-directory query reaches the upstream and upstream TTLs stay
authoritative. The directory lookup cache below is separate and applies
only to `<service>.<suffix>` names.

## Local-proxy upstream Host policy (Pinggy requirement)

> **Pinggy requires endpoint Host rewriting.** Pinggy HTTPS tunnel edges close
> the connection when a plain HTTP request carries the directory name
> (`demo.dir`) in `Host`. Every service reached through `local-proxy` whose
> endpoint lease is an HTTPS Pinggy tunnel must set
> `"upstreamHostMode": "endpoint"` in its service config. The default
> `"preserve"` keeps the client `Host` for ordinary virtual-host origins.

Per-service `upstreamHostMode` has two values:

- `preserve` (default, also when omitted): forward the client `Host` header
  unchanged (virtual-host origins keep working).
- `endpoint`: replace the validated request `Host` with the endpoint
  authority (hostname, and `:port` only when non-default) for plain or
  TLS-terminated HTTP clients forwarded to an HTTPS endpoint lease;
  HTTP-to-HTTP forwarding and raw TLS passthrough keep their existing
  behavior.

`local-proxy` reads the mode from the agent config service entry; there is
no global CLI flag. Unknown values fail config validation closed. The earlier
`rewriteHost` boolean was replaced by `upstreamHostMode` before merge and is
rejected as an unknown field. Service identity normalization (`demo` or
`demo.dir` to the same key) applies to the mode too. Example:
`config/egress-proxy.json.example`.

## QUIC data plane and fallback

Epic 14 (#405, decision 0168, [quic-data-plane](quic-data-plane.md)) makes
QUIC the preferred transfer between resolver/local-proxy and the publisher
endpoint lease while keeping the primary `endpoint` as TCP/HTTPS fallback. A
QUIC binding is an additive `quic://host[:port]` candidate in the same
generation; clients in `quic.mode=auto` (default) probe QUIC candidates first
with a PRQ1 PROBE stream, fall back to the same-generation TCP endpoint only
for transport failures before client bytes, and fail closed with no fallback
on expired/revoked/stale lookups, malformed input or TLS/trust failures.
`require` never falls back and `off` keeps existing TCP behavior. A configured
HTTP CONNECT egress proxy is TCP-only, so QUIC is skipped and TCP fallback is
used through it in `auto`/`off`; `require` fails closed. Implementation is
split across #407-#413; current behavior is unchanged by this design task.

## Local-proxy TLS termination

`phone-router-agent local-proxy --tls-cert-dir DIR` enables client TLS
termination for configured `.dir` names (decision 0172, #380). `DIR` is a
device-local CA directory from the local CA work (#379, PR #393) containing
`ca-cert.pem` and per-name `<name>.cert.pem` / `<name>.key.pem` files; the
proxy never reads `ca-key.pem`. Without the flag, TLS clients keep raw
passthrough to the endpoint lease (decision 0151).

When enabled, a TLS ClientHello for a configured directory name loads that
name's leaf, verifies the leaf against `ca-cert.pem` (validity window, DNS
name, `serverAuth`, CA signature), requires leaf key mode `0600` without
symlinks and completes the TLS handshake bounded by the sniff timeout. The
decrypted HTTP request is parsed, its normalized `Host` must equal the TLS
SNI name, and it is forwarded through the same probed endpoint lease path as
plain HTTP: HTTP-to-HTTP plaintext, HTTP-to-HTTPS verified TLS to the endpoint
hostname, and per-service `upstreamHostMode: "endpoint"` rewriting the
decrypted `Host` to the endpoint authority for HTTPS leases (`preserve`
default keeps the client `Host`). Missing, expired, wrong-name, wrong-CA or
loose-permission leaves, invalid CA directories or mismatched Host headers
close before any lease lookup or dial. Files are reloaded per connection, so
a replaced leaf applies on the next connection; signed trust bundles (#378)
and browser verification (#382) remain separate follow-ups (NixOS trust-store
installation #381 and CA rotation/revocation #383 are implemented in decisions
0169/0171). Loopback port 443 is selected with `--listen 127.0.0.1:443` and
needs host privilege or `CAP_NET_BIND_SERVICE` to bind.

## Endpoint probe and failure repeat

Both resolver surfaces (local DNS mode and `local-proxy`) wrap directory
lookups in `resolve.LeaseResolver` (decision 0159, #338) before accepting a
lease:

- each lookup is validated (service match, shape, unexpired `expiresAt`)
  before probing; invalid, expired, 404, auth and malformed lookups fail
  closed without probing or retrying;
- the exact `lookup.Endpoint` public lease address is probed, not candidates,
  fallback or the publisher origin: `http(s)` uses a bearer-free,
  redirect-free `HEAD` with status <500 reachable (5xx/transport errors fail),
  `tcp://host:port`/`host:port` uses a TCP connect, and malformed/unsupported
  endpoints fail closed;
- a failed probe discards that candidate and asks the directory
  (`/_resolve/<directory-name>`) again, up to 3 attempts in total by default
  (`LeaseAttempts`, `Attempts`) within a 5 s probe budget. Each attempt may
  use the remaining budget capped by `ProbeTimeout` (default 5 s), so a slow
  CONNECT/TLS/HEAD attempt succeeds while fast failures still retry; all
  failed attempts return `ErrProbeFailed` with no lease;
- every lookup probes the accepted lease; there is no positive probe cache,
  so a dead lease is detected immediately instead of being masked;
- DNS caches and answers only a probed lease; while a replacement probe fails,
  an unexpired cached generation keeps answering with a warning until its
  `expiresAt`, then fails closed as SERVFAIL. Without an unexpired cache, all
  failed probes return SERVFAIL (404/revocation still removes the cache and
  returns NXDOMAIN);
- `local-proxy` probes before forwarding any client bytes and only dials the
  accepted lease endpoint; failed candidates never receive data, all-failed
  attempts close the connection fail-closed, and the existing 5 s lookup
  context bounds the probe/repeat sequence per connection. HTTPS probes honor
  the proxy's configured root pool.

## Egress proxy for probe and forwarding

Optional explicit opt-in proxy config (`PHONE_ROUTER_EGRESS_PROXY` >
`egressProxyFile` > inline `egressProxy`) selects one shared
`agent/egressproxy` HTTP CONNECT dialer for resolver lease probes,
local-proxy forwarding and resolver DoH. Config precedence, credential
handling, `noProxy`, adaptive probing, the single UDP/DoH `upstream`,
per-service `upstreamHostMode` and `demo`/`demo.dir` identity are defined in
decisions [0163](../decisions/0163-egress-proxy-connect.md) and
[0164](../decisions/0164-local-proxy-endpoint-host.md). The flow is
[use case 6](../use-cases/06-egress-proxy/README.md) and the single config
example is `config/egress-proxy.json.example`.

## Lookup cache and fail-closed lifecycle

Lookups use the existing `resolve` client
(`GET /_resolve/<directory-name>`, bearer token, 5 s timeout, no redirects,
1 MiB cap) and are cached per full directory name:

- a fresh entry (30 s cache TTL and before lease expiry) answers without a
  directory call; concurrent lookups for the same service are coalesced;
- after the TTL a newer or equal generation refreshes the entry; a lower
  generation never downgrades an unexpired entry;
- `ErrUnreachable` may serve an unexpired cached entry until `expiresAt`, then
  fails closed as SERVFAIL; 404 removes the cache and returns NXDOMAIN; auth
  failures and malformed directory responses fail closed with no stale
  fallback;
- no network I/O happens under the cache mutex, so a slow directory or
  upstream cannot stall other names.

The resolver answers the configured local answer IP, not the rotating tunnel
endpoint; the local proxy (#330, decision 0151) and on-demand publisher lease
request (#332, decision 0156) are implemented separately, directory-owned
lease control (#331, decision 0157) lives on device B, resolver-side endpoint
probing and bounded failure repeat (#338, decision 0159) are wired into both
local DNS mode and `local-proxy`, and TLS naming is decided in #339
(decision 0158: owned-domain `<service>.<D>` / `registrar.<D>` names, ACME
DNS-01 wildcard certificates; local-proxy TLS termination for `.dir` local-CA
leaf files is implemented in #380, decision 0172, while owned-domain ACME
certificate loading remains future). Signed directory trust-bundle
distribution is implemented in #378 (decision 0165,
[trust-bundle](trust-bundle.md)); CA rotation/revocation is implemented in
decision 0171.
Per-service migration to this path (dual-run, drain old connections, raw
TCP/SSH kept on legacy/`ssh-proxy`, rollback until verified drain) is designed
in #340 (decision 0161), use case 5 in docs/use-cases.

## Local CA for .dir certificates

`agent/localca` (decision 0166) creates a local P-256 CA for `.dir`
development names. The CA certificate is the public PEM trust bundle and all
private keys (CA and per-name leaf) stay on disk with mode 0600; writes are
atomic and loading fails closed on incomplete CA state, loose key
permissions, a key/certificate mismatch or an expired CA.
`phone-router-agent ca bundle --dir DIR` prints only the public CA
certificate, and `ca issue --dir DIR --name demo.dir` stores a 90-day server
certificate for one validated `.dir` name. Private keys are never printed or
sent to the directory; the directory trust-bundle endpoint is #378
([trust-bundle](trust-bundle.md)), local-proxy TLS termination (#380) is
implemented (decision 0172), NixOS trust installation (#381, decision 0169)
and CA rotation/revocation (#383, decision 0171) are implemented separately,
while browser verification (#382, decision 0185) is this branch.
