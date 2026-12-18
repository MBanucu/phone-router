---
title: Redirect route (T1.5.3)
description: "GET /<service> returns 302 to current endpoint, query kept, redirect audit row; 404/405 boundaries."
status: accepted
date: 2026-12-18
tags: [resolution, http]
type: decision
---

# Redirect route (T1.5.3)

`core.resolution.RedirectRoutes` serves `GET /<service>` for one top-level path segment that does not start with `/_` (health, admin, and `/_resolve` keep their own handlers). It looks up the current endpoint by service in `SqliteEndpointDao` and returns `302 Found` with `Location` set to `endpoint.endpoint()`; a request query string is carried over to the `Location`. Unknown service returns `404 Not Found`; non-GET returns `405 Method Not Allowed` with `Allow: GET`. A successful redirect appends an `AuditEntry` with action `redirect`, actor = request peer address, service, and endpoint generation. The route stays public until directory login (T1.4.4) lands. Deep-path mapping (`/site/docs` → `<endpoint>/docs`) is left to T1.5.4, so nested paths return 404 for now. `Response.methodNotAllowed(allow)` centralizes the 405 response builder shared by the resolution handlers and admin responses.
