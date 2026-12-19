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
  `registrar.<D>` with ACME DNS-01 wildcard certificates (decision 0158).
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
  authority (hostname, and `:port` only when non-default) for plain HTTP
  clients forwarded to an HTTPS endpoint lease; HTTP-to-HTTP forwarding and
  TLS passthrough keep their existing behavior.

`local-proxy` reads the mode from the agent config service entry; there is
no global CLI flag. Unknown values fail config validation closed. The earlier
`rewriteHost` boolean was replaced by `upstreamHostMode` before merge and is
rejected as an unknown field. Service identity normalization (`demo` or
`demo.dir` to the same key) applies to the mode too. Example:
`config/egress-proxy.json.example`.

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

Optional explicit opt-in `PHONE_ROUTER_EGRESS_PROXY` > `egressProxyFile`
(`0600`, no symlink) > inline `egressProxy` selects one shared
`agent/egressproxy` HTTP CONNECT dialer for resolver lease probes,
local-proxy forwarding and resolver DoH (decision 0163, #354; one example
`config/egress-proxy.json.example`):

- Env overrides configured fields with a credential-free warning; inline
  credentials and wide permissions warn on every CLI mode; `--print-config`
  redacts userinfo and errors never include credentials.
- `noProxy` is explicit config only (no implicit `NO_PROXY`/`no_proxy` env
  read) plus default loopback bypass; proxy hostnames use dual-stack Happy
  Eyeballs and IPv6 literals are canonical.
- CONNECT accepts bounded `2xx`; `407` reports a sanitized auth challenge;
  malformed/oversized/non-`2xx` responses fail closed. The tunnel preserves
  buffered bytes, clears deadlines and delegates half-close.
- Endpoint probes adapt within the 5 s query/lookup budget (up to 3 attempts,
  each able to use the remaining time) and every lookup probes the accepted
  lease with no positive probe cache masking a dead lease.
- Plain HTTP to an `https` lease preserves client `Host` by default;
  per-service `upstreamHostMode: "endpoint"` opts in to endpoint-authority
  `Host` rewriting (absolute-form and HTTP/1.0 edge cases handled; no global
  CLI flag). Local-proxy services accept `demo` or `demo.dir` and normalize
  the suffix (`dir`/`.dir` to `.dir`; canonical form is label `demo` with
  `resolver.suffix`). See decision 0164.
- Opt-in live smoke runs only with `PHONE_ROUTER_LIVE_EGRESS_PROXY` set
  (optional `_USER`/`_PASSWORD`): `go test ./egressproxy -run
  TestLiveEgressProxySmoke -v`.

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
DNS-01 wildcard certificates, local proxy termination when implemented).
Per-service migration to this path (dual-run, drain old connections, raw
TCP/SSH kept on legacy/`ssh-proxy`, rollback until verified drain) is designed
in #340 (decision 0161), use case 5 in docs/use-cases.
