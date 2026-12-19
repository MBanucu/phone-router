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
- `upstream`: required DNS `host:port` for non-directory names.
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
- Names outside the suffix are forwarded over UDP to `upstream` with a 2 s
  timeout and response ID/QR validation; upstream failure returns SERVFAIL.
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
  (`/_resolve/<directory-name>`) again, up to 3 attempts by default
  (`LeaseAttempts`, `Attempts`), each probe bounded by 2 s
  (`ProbeTimeout`) within the caller context; all failed attempts return
  `ErrProbeFailed` with no lease;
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

On a proxy-only VM, directory lookup works through the proxy environment but
the lease probe and local-proxy dialed the endpoint lease directly. Optional
explicit opt-in `egressProxy` config (or `PHONE_ROUTER_EGRESS_PROXY`, which
overrides it) selects one shared `agent/egressproxy` HTTP CONNECT dialer used
by `Prober` endpoint probes in both resolver modes and by local-proxy
forwarding (decision 0163, #354):

- proxy URLs must be `http` or `https` origins; credentials come from URL
  userinfo in the env or config file and are never logged, never included in
  errors, and rendered as `[REDACTED]` by `--print-config`;
- `NO_PROXY`/`no_proxy` bypasses matching names, suffixes, optional ports, IPs
  and CIDRs; unset `egressProxy` keeps direct dialing unchanged;
- malformed, rejected (`407`/non-`200`), oversized or unavailable proxy
  responses fail closed: probes repeat/discard and fail with `ErrProbeFailed`
  (SERVFAIL for DNS, closed connection for local-proxy), with no client bytes
  forwarded;
- plain HTTP clients forwarded to an `https` endpoint lease get the endpoint
  authority as upstream `Host` (default port omitted, IPv6 bracketed) so
  tunnel edges such as Pinggy route the request; the probe already uses the
  endpoint host, while raw TLS passthrough and HTTP-to-HTTP forwarding stay
  unchanged (decision 0164, #354).
- non-directory upstream DNS is still direct UDP; DoH through the proxy for
  public names is follow-up work.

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
in #340 (decision 0161), use case 6 in docs/use-cases.
