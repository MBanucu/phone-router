---
title: "Repackaging and stream migration to the directory network (#340)"
description: "Migrate the existing phone-router deployment to the directory network one service at a time: repackage existing roles, configs and data additively around the same Go binary and Android app, dual-run the legacy path while the directory name is published and probed, switch only new connections to the stable directory name, then drain and retire the legacy path without breaking live streams."
status: accepted
date: 2026-12-19
tags: [migration, repackaging, streams, directory, resolver, publisher, epic-10]
type: decision
---

# Repackaging and stream migration to the directory network (#340)

## Decision

- Repackaging is in place, not a new distribution: keep the one Android
  directory app on device B and the one static Go binary on devices A/C with
  its existing modes. The migration changes roles, configs and data in
  additive steps; it does not rename the APK/package, split the agent into new
  binaries or destructure the SQLite registry.
- Repackage each existing surface as follows, with coexistence until the
  legacy path is retired:
  - **Device A publisher**: reuse the existing gadget token and agent config;
    add the optional `registrar` block (hostname `registrar.<D>`, loopback
    `dnsListen`/`apiListen`, API key file or env), optional `onDemand` on the
    service that the origin registers, and the directory-armed
    providers/templates from decision 0157. Keep the existing service
    `provider` field as the local allowlist/fallback until the directory arms
    a provider, so old configs still validate and start.
  - **Device B directory**: additive SQLite schema only (existing routes,
    gadgets, endpoints, audit rows and tokens stay intact). Published
    directory names live in `published_names` (`name -> origin:host`,
    ownership/generation fencing, expiry) beside legacy routes; legacy stored
    endpoints keep precedence and `/_resolve` falls back to publishing only
    when no unexpired stored endpoint exists. Directory-controlled leases are
    held in memory/controller state (decision 0157), not written into legacy
    route rows.
  - **Device C resolver**: add the `resolver` config block and run the
    existing binary's `resolver` and `local-proxy` modes, plus the TLS
    certificate reference from decision 0158 when that follow-up lands.
    Clients move from legacy path URLs `<ngrok-domain>/<service>` to
    directory names `https://<service>.<D>` (or plain-HTTP/raw-passthrough
    `.dir` in development); no client provider or tunnel configuration is
    added.
  - **Control plane**: the existing ngrok dev domain stays the stable
    control-plane rendezvous for B and agents. Do not start ngrok, move the
    dev domain, restart sshd or disturb the running herdr setup as part of
    this design; live cutover needs Michael's explicit go-ahead per step
    (decision 0041).
- Use a per-service **dual-run, make-before-break** migration:
  1. **Prepare**: land additive schema/config support; both legacy routes and
     published names can exist without changing live behavior.
  2. **Publish and verify**: the origin registers `<service>.<D>` through the
     intercepted virtual registrar; the publisher declares `name ->
     origin:host` to B over its outbound agent connection. The legacy route
     keeps serving. Verify B recorded the name and no endpoint lease is stored
     for it.
  3. **Resolve and probe on C**: enable local DNS and local proxy, then
     resolve/probe the publisher through the candidate lease (the #338 probe
     and failure-repeat path). Failed probes never receive client data and
     stay off the new path; the legacy route remains the fallback.
  4. **Switch new connections only**: once the probe succeeds, clients of
     that service use the stable directory name. Existing connections stay
     pinned to the connection/generation they opened on and drain; new
     connections use the current lease. Do not splice or migrate bytes of a
     live stream in place.
  5. **Drain and retire**: after the old connections close and the agreed
     drain window passes, remove the legacy route/declaration and rotate the
     retired credential. Keep the legacy path as rollback until that point;
     rollback means pointing clients back to the existing legacy URL, with
     the old route/token still valid.
- Stream behavior is explicit per connection and per protocol:
  - The local proxy accepts a connection, maps SNI or HTTP/1.x `Host` (or TLS
    termination with the owned-domain wildcard certificate once implemented
    per decision 0158), resolves the current lease and relays bytes directly
    to the endpoint; B and ngrok never carry service data.
  - Plain HTTP/1.1, HTTPS, WebSocket upgrades and SSE responses are opaque
    byte streams after the accepted first request, so long-lived connections
    survive lease rotation only by staying on their original lease until
    close; rotation applies to new connections.
  - The current proxy is HTTP/1.x only, rejects `CONNECT`, does not support
    HTTP/2 ALPN, and does not proxy arbitrary raw TCP. Keep SSH/TCP streams on
    the legacy route / `ssh-proxy` direct-TCP candidate path until a local
    TCP proxy design exists; do not route them through the HTTP local proxy or
    terminate sshd to force the change.
  - Legacy `/_events` WSS/SSE subscriber streams and the daemon cache remain
    supported during migration; they are not required to move a service name
    to the directory network. A client using resolver local DNS/local proxy
    gets lease changes by resolving per new connection instead of subscribing
    to endpoint events.
- Fail-closed and lifecycle rules carry over unchanged: expired/revoked
  leases, unknown names, malformed SNI/Host or auth failures close or return
  404/NXDOMAIN and never fall back to a legacy or stale endpoint; a missing,
  expired or malformed certificate refuses directory-name TLS; revocation
  closes live agent/subscriber sockets; the directory never stores or proxies
  service data for published names. Repackaging never performs a destructive
  data migration and never requires a fresh install or wiped app data.

## Rationale

The new directory network adds a stable directory name and resolver-side
local endpoint while the phone already serves real traffic through legacy
routes and the Go agent. A per-service dual-run keeps herdr and other live
streams reachable during the change, separates control-plane setup from each
service cutover, and lets every step be verified and rolled back without
rewriting the registry or replacing the binaries. Pinning existing streams to
their original connection matches the make-before-break lease switch already
used for endpoint generations and avoids pretending that a local byte relay
can move an open TCP/TLS stream between leases.

## Alternatives rejected

- Big-bang cutover of all routes and clients at once: one failed probe or TLS
  misconfiguration would take every live stream down, violating herdr
  reachability during migration.
- In-place stream migration between leases: the resolver proxy is a byte
  relay with no application-layer framing or state transfer; moving an open
  TLS/TCP stream to a new endpoint would corrupt or leak it.
- A second agent binary or repackaged app/day-one config schema change: adds
  deployment and compatibility risk without changing the directory protocol;
  one binary with additive config blocks and one additive database schema is
  enough.
- Routing legacy TCP/SSH through the HTTP local proxy or the directory: the
  proxy rejects non-HTTP/TLS streams and the directory is control-plane only;
  SSH keeps the existing `ssh-proxy`/legacy path until a TCP proxy is
  designed.
- Migrating endpoint data or deleting legacy rows in place: destructive and
  unnecessary; legacy routes/endpoints and `published_names` coexist with
  legacy precedence, and retirement is an explicit later cleanup after drain.

## Scope

Docs/design only. This task adds the migration use case graphs and decision
record; it does not change production code, configs, database schema, live
phone setup, ngrok/domain state or sshd. Certificate provisioning/loading and
resolver-proxy TLS termination from decision 0158 remain separate
implementation work, as do resolver probe/failure repeat (#338), on-demand
lease protocol contract (#337) and A/B/C end-to-end smoke (#341).

## Verification

Docs-only change: `python3 scripts/use_case_svgs.py`,
`python3 scripts/wiki_lint.py`, `python3 scripts/wiki_log_index.py --check`,
`python3 -I _tools/index.py docs/decisions` and
`python3 -I _tools/links.py`. No production code or testable behavior changed,
so `no-test-required` applies and no TDD code red/green cycle applies.
