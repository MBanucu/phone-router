# Use case 6 — repackaging and stream migration

The directory network is not a fresh install: the phone already serves live
services through legacy routes, the directory app and the Go agent. Migration
repackages the existing roles, configs and data in place and moves one
service at a time to its stable directory name, while the legacy path keeps
serving until the last stream drains. The design is recorded in decision 0161
and this use case adds no production behavior or live changes.

## Repackaging map

| Existing surface | Repackaged role | Compatibility rule |
|---|---|---|
| Android directory app on B | same app, same package, additive SQLite schema | existing routes, gadgets, endpoints, tokens and audit log stay intact; `published_names` is additive, legacy endpoints keep precedence |
| Go agent binary on A/C | same single binary, existing modes plus `registrar`, `onDemand`, `resolver`, `local-proxy` | no second binary or provider catalog; existing `provider` field stays the local allowlist/fallback until B arms templates (decision 0157) |
| Legacy route `/<service>` → endpoint | directory name `<service>.<D>` → origin host → endpoint lease | old route remains active for rollback until new connections use the directory name and old streams drain |
| Per-gadget service tunnel config | publisher declaration via virtual registrar (`registrar.<D>` API key) and B-owned provider policy | same gadget token and token file; API key is a separate 0600 file or env secret, never argv/logs |
| Stored endpoint lease on B | published name `name -> origin:host` with no stored lease | B relays on-demand lease responses (0156) and controls agent leases (0157) without writing endpoint rows for published names |
| Legacy redirects, shortcut candidates, daemon/SSE subscribers | unchanged during migration; resolver local DNS + local proxy for new connections | client moves from path URL to `https://<service>.<D>` (or `.dir` development suffix); no provider config on C |
| Raw TCP/SSH route | keep legacy route / `ssh-proxy` direct-TCP candidates | local proxy is HTTP/1.x + TLS only, rejects `CONNECT`; no TCP proxy yet, never restart sshd for migration |

## Step 1 — Repackage roles and configs in place

![Step 1: the existing app and Go binary are repackaged by additive config and schema changes on devices A, B and C while legacy routes stay active](step-01-repackage-roles.svg)

Nothing new is installed. Device A adds the `registrar` config block and an
`onDemand` service for the origin, reusing its gadget token; the existing
`provider` field remains the local allowlist and fallback until B arms
templates. Device B keeps the same Android app and registry, adding only the
`published_names` schema beside legacy routes and endpoints. Device C runs
the same Go binary with the new `resolver` and `local-proxy` modes and a
config suffix `<D>`; the certificate file from decision 0158 (mode 0600) is
referenced, not embedded, and TLS termination follows separately. The
control-plane ngrok domain and running herdr/sshd processes are untouched.

## Step 2 — Dual-run publish and verify the new name

![Step 2: the origin registers the directory name through the publisher, the publisher declares it to B through the control plane, legacy routes keep serving, and C resolves and probes the new lease](step-02-dual-run-publish.svg)

The origin calls `registrar.<D>` locally. The publisher intercepts it and
declares `name -> origin:host` to B over its outbound agent connection; B
records the published name with ownership/generation fencing and still stores
no endpoint lease for it. Legacy routes, endpoints and their subscribers keep
serving untouched. On C the resolver asks B for `<service>.<D>`; B requests
or reuses a lease from the publisher and returns the lease URL, and the
resolver probes the publisher through that exact lease (the #338 probe and
failure-repeat path). A failed probe is discarded and never carries client
data; the legacy path remains the fallback.

## Step 3 — Switch new connections, drain old streams

![Step 3: new client connections use the directory name through the resolver and current lease while existing streams stay pinned to their old connection and generation until they close](step-03-switch-new-streams.svg)

On probe success, new connections for that service use the stable directory
name. Clients resolve through local DNS and reach the local proxy; the proxy
maps SNI or HTTP/1.x `Host` to the configured service name, resolves the
current lease and relays bytes directly to the endpoint, so B and ngrok never
carry service traffic. Existing streams remain pinned to the lease and
generation they opened on and drain normally; bytes are never spliced from an
old lease into a new one. Plain HTTP/1.1, HTTPS, WebSocket upgrades and SSE
streams are opaque byte relays after the accepted request; the current proxy
is HTTP/1.x only with no `CONNECT` or HTTP/2, so raw TCP/SSH stays on the
legacy/`ssh-proxy` path. Legacy `/_events` subscribers and the daemon cache
keep working independently.

## Step 4 — Drain, retire and keep rollback

![Step 4: rollback stays available until old streams drain and the old route is retired; after the drain window the legacy route and credential are removed and the new directory path remains](step-04-drain-retire-rollback.svg)

The legacy route, token and declaration stay valid while existing streams
finish. If the new name fails verification, point clients back to the legacy
URL: the old path was never removed, so rollback is a client switch, not a
data restore. After the agreed drain window and verified probe, remove the
legacy route/declaration and retire the old credential; do not rewrite or
delete legacy rows destructively. Expired/revoked leases, unknown names,
malformed SNI/`Host`, auth failures and missing/expired certificates fail
closed with 404/NXDOMAIN or a closed connection, never a stale or legacy
endpoint. The ngrok control domain stays in place and sshd/herdr are never
restarted for migration; any live cutover needs Michael's explicit go-ahead.

## Validation

`python3 scripts/use_case_svgs.py` checks this folder's XML, step embedding
order, single-headed boundary arrows and text overlap. Decision 0161 records
the migration design; no production code or config changed in this task.
