---
title: "Publisher virtual registrar interception (#328)"
description: "The Go publisher agent optionally runs a loopback-only DNS interceptor for one registrar hostname and a bearer-key registrar API (register/renew/delete) that turns origin calls into fenced name->origin declarations stored by the directory on /_publish; no endpoint lease is stored."
status: accepted
date: 2026-12-19
tags: [agent, go, registrar, dns, publish, directory]
type: decision
---

# Publisher virtual registrar interception (#328)

History: originally recorded as decision `0151`; renumbered to `0152` and then `0153` under [#344](https://github.com/MBanucu/phone-router/pull/344) after rebasing onto main so each decision has one number (`0151` is [Go agent SNI/Host local proxy to endpoint lease (#330)](0151-go-agent-local-sni-host-proxy.md) and `0152` is [Resolver agent mode and local DNS server (#329)](0152-resolver-local-dns.md)).

## Decision

- `config.Config` gains an optional `registrar` block with `hostname`,
  loopback-only `dnsListen` and `apiListen` (`127.0.0.1:<port>`, non-zero
  port), and `apiKeyFile` (relative to the config file; secret also accepted
  from `PHONE_ROUTER_REGISTRAR_API_KEY`). Hostnames normalize to lowercase;
  invalid hosts, wildcard/non-loopback listeners and missing/empty/unsafe
  keys fail closed. `--print-config` renders `apiKey` as `[REDACTED]` and
  never includes the raw key.
- `agent/registrar` runs two local listeners when the config block is present,
  wired into the live Go agent CLI (`runAgent`/`startRegistrar`) alongside the
  existing WSS client and shut down with its context:
  - DNS interception on both UDP and TCP answers `A` for the exact configured
    registrar hostname with `127.0.0.1`, returns `NOERROR` with no answers for
    `AAAA`/other types on that name, `REFUSED` for unrelated names, and
    `FORMERR` for malformed/non-standard queries. It is never an open/recursive
    resolver, bounds packet/TCP frame size, caps TCP connections and deadlines,
    and fails closed on shutdown.
  - HTTP registrar API at `POST /api/register` (`{name, origin}`),
    `POST /api/renew` (`{name}`) and `POST /api/delete` (`{name}`). Requests
    must carry the configured registrar hostname in `Host`, a constant-time
    `Authorization: Bearer <apiKey>` credential (failed guesses are throttled
    with 429 + `Retry-After`, while a valid key still works), JSON content type
    and a 4 KiB bounded strict body. Directory names use DNS hostname rules;
    origins must be local loopback `host:port` (no scheme/path/remote host).
    Names are serialized per name without holding the shared lock during
    directory I/O; generation starts at 1 and increments across delete/re-register.
  - Local registrations use the 15 min lease default; renewal extends them and
    doubles as heartbeat; expiry withdraws locally fail-closed and calls the
    declarer delete (the directory lease also expires server-side). Directory
    declaration failures return 502 without storing local state or leaking the
    upstream error; invalid conflict/error responses are rejected.
- `agent/registrar.HTTPDeclarer` translates register/renew/delete to
  `POST <directoryUrl>/_publish` using the gadget bearer token, a bounded 5 s
  client timeout, redirects refused, 64 KiB response cap and strict response
  validation (`name`, `origin`, `generation`, `expiresAt`, or delete
  `deleted: true`). No token or secret is logged.
- Directory SQLite schema adds `published_names` (`RegistryDatabase` v8,
  additive `CREATE TABLE IF NOT EXISTS`): `PublishedName` +
  `SqlitePublishedNameDao` store `name -> origin` with owning gadget,
  generation, expiry and update time. Register upserts idempotently at the
  same generation/origin, fences stale generation and cross-gadget ownership,
  and reclaims expired rows; renew requires matching owner/generation and an
  unexpired lease; delete requires matching owner/generation; expired rows are
  pruned from the 1 s `RouterHandler.tick`.
- `core.publish.PublishEndpoint` serves `POST /_publish` behind per-gadget
  bearer auth via `TokenGadgetLookup`, mirroring the existing unauthenticated
  privacy response for missing/unknown tokens. It accepts only the exact
  action field set, validates name/origin/generation and bounded
  `ttlSeconds` (1..86400), returns the declaration JSON on register/renew,
  `{"name":...,"deleted":true}` on delete, and fails closed with 400/401/404/
  405/409/413/415. `RouterHandler` routes `/_publish` and owns the endpoint.

## Scope boundary

This completes use case 1 publication on the publisher and directory sides:
`name -> origin:host` is recorded with no endpoint lease stored at B. The
resolver agent/local DNS (#329), SNI/Host proxy (#330), directory-owned lease
control (#331), on-demand publisher lease spin-up (#332) and TLS naming/e2e
remain separate issues; `/_publish` is currently consumed only by the
publisher agent's declarer.

## Rationale

The publisher is device A's local DNS server and registrar front-end, so an
origin service only needs a registrar URL and API key instead of directory
protocol, token or tunnel knowledge. Keeping the registrar API key separate
from the directory gadget token limits credential exposure; loopback-only
listeners and loopback origins prevent the agent becoming an open resolver or
remote-origin proxy. Recording only the name mapping at B matches the naming
model and avoids storing endpoint lease state that does not belong there.

## Verification

Go red/green: `agent/config/config_test.go` registrar parsing/redaction/bad
config cases; `agent/registrar/registrar_test.go` DNS UDP/TCP interception and
malformed queries, register/renew/delete lifecycle, directory failure
rollback, expiry withdrawal, Host/auth throttling/malformed body/oversize
fail-closed cases, strict HTTP declarer actions/response validation, invalid
server config; CLI wiring test
`TestRunPublisherRegistrarInterceptsDNSAndPublishesToDirectory` drives the live
agent process through registrar start, DNS interception, HTTP register and
directory `/_publish`. `go vet ./...`, `go test ./...`, `gofmt -l .` green.

Java red/green: `SqlitePublishedNameDaoTest` covers persistence, renew,
ownership/generation fencing and expiry/reclaim; `PublishEndpointTest` covers
register/renew/delete, ownership conflicts, auth, methods, content type,
malformed/oversized/unknown-field bodies and pruning; `RouterHandlerTest`
covers `/_publish` wiring through gadget bearer auth, persistence and 401/405.
`./format.sh --check`, `./test.sh` and wiki lint green.

## Alternatives rejected

- Reusing the directory gadget token as the origin-facing registrar API key:
  exposes directory control credentials to origin services.
- Running a general-purpose recursive local DNS resolver: unnecessary and
  would turn device A into an open resolver; only the exact registrar hostname
  is intercepted and everything else is refused.
- Accepting arbitrary origin hosts/schemes from registrar calls: would let an
  origin map remote or malformed targets; only loopback `host:port` is accepted.
- Declaring names through the existing admin route CRUD API: requires the
  directory admin token, conflates routes with names, and does not model
  publisher ownership/generation fencing or lease expiry.
- Only storing declarations locally on A: does not complete use case 1's
  declaration to B; the directory's `/_publish` endpoint is the minimal B-side
  storage for `name -> origin:host`.
