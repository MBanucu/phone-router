---
title: Resolution safety, expiry, validation and audit retention (#219)
description: "Fail-closed browser redirects, read-time expiry checks with 1 s lease withdrawal, strict address/publicPath validation, endpoint ownership fencing, cover/import audit+events, bounded paginated audit log and tokenHash-free Gadget JSON."
status: accepted
date: 2026-12-18
tags: [resolution, auth, expiry, validation, ownership, audit, events, security]
type: decision
---

# Resolution safety, expiry, validation and audit retention (#219)

- **Fail-closed browser surface.** `BrowserAuth` denies unknown service paths (same plain `404` as protected paths) while allowing internal `/_...` endpoints through to their own guards; `Route.publicPath` is validated as exactly one `/<segment>` segment that does not start with `_` or contain whitespace/control/`?`/`#`/`\`. `RedirectRoutes` redirects only when a route exists with `publicPath=/<service>`, status `active`, resolution `redirect`, and shortcut mode not `local-only`. Deep paths and query strings remain supported.
- **Read-time expiry.** `ResolutionRoutes` and `RedirectRoutes` return 404 when the endpoint lease or endpoint expiry is at or before now; resolve omits expired candidates. `RouterService`'s existing 1 s tick calls `withdrawExpiredLeases()`, so `LeaseExpiry.withdrawExpired` now has a production caller without adding a new timer thread.
- **Address boundaries.** `Endpoint.endpoint`, `Endpoint.fallback`, `Candidate.address` and `RegisterEndpointMessage.endpoint` accept only `http(s)://host[:port]` or `host:port` (TCP), reject whitespace, control characters and CR/LF, and reject non-http(s) schemes (`javascript:`, `data:`, `ftp:`), paths, userinfo and invalid ports. `Response` rejects CR/LF/NUL in header names/values and `HttpServer.writeResponse` independently refuses CR/LF before writing the head, preventing response splitting.
- **Ownership fencing.** `SqliteEndpointDao.flip` and `adopt` reject a different gadget for an existing service with `OwnershipConflictException` (after stale-generation fencing); the explicit administrative `restore` path used by registry import bypasses ownership and remains guarded by strict record validation.
- **Audit and events.** `AuditAction` gains `withdraw`, `revoke` and `import`. Withdrawing by service/gadget/expiry records a `withdraw` audit row and an `endpoint.retired` event; gadget revocation records `revoke`; registry import records `import` rows and `endpoint.changed` events inside the import transaction, with live events published after commit. `SqliteAuditDao` caps retained rows at 1000 (configurable), prunes the oldest on append, and `GET /_admin/audit` supports validated `limit`/`offset` pagination instead of materializing the whole table.
- **Gadget JSON.** `Gadget.toJson()` no longer emits `tokenHash`; token hashes stay at rest only.

Alternatives: redirecting on any endpoint row (rejected: leaked stale endpoints and bypassed route status/auth policy); relying only on the 1 s withdrawal tick for expiry (rejected: reads could still serve expired leases for up to a tick); blacklisting `javascript:` only (rejected: other schemes, CRLF and malformed hosts still leaked); checking ownership only in reconnect reconciliation (rejected: direct DAO callers could still take over a service); unbounded audit with filtering in `AdminAudit` (rejected: still materialized the full table and grew without bound); redacting tokenHash only in admin rendering (rejected: any `Gadget.toJson` caller could leak it).
