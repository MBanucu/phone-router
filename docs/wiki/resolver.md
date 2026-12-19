# Resolver agent mode and local DNS

The Go agent's `resolver` mode is the device C role from the architecture
space (decision 0152, issue #329): a thin local DNS server that resolves
`<service>.<suffix>` directory names through the directory's `/_resolve`
control plane and forwards everything else upstream. It does not proxy service
traffic or own lease policy.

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
  the remaining lookup `expiresAt` and 30 s.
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

## Lookup cache and fail-closed lifecycle

Lookups use the existing `resolve` client (`GET /_resolve/<service>`, bearer
token, 5 s timeout, no redirects, 1 MiB cap) and are cached per service:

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
endpoint; the local proxy (#330) and on-demand publisher lease request (#332,
decision 0156) are implemented separately, directory-owned lease control
(#331, decision 0157) lives on device B, and TLS naming is decided in #339
(decision 0158: owned-domain `<service>.<D>` / `registrar.<D>` names, ACME
DNS-01 wildcard certificates, local proxy termination when implemented).
