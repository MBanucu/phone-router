---
title: Admin routes API (T1.3.5)
description: "/_admin/routes CRUD with 201/200/204/400/404/405/409; RouterHandler delegates to AdminRoutes."
status: accepted
date: 2026-12-18
tags: [admin, http]
type: decision
---

# Admin routes API (T1.3.5)

`core.admin.AdminRoutes` serves `GET /_admin/routes` (JSON array sorted by name) and `POST /_admin/routes` (create, 201), plus `GET|PUT|DELETE /_admin/routes/<name>` (read, replace, delete -> 204). Route JSON uses `Route.toJson()`/`fromJson`; invalid JSON or invalid route fields return 400 with the validation message, duplicate name or `publicPath` return 409, a missing route returns 404, and unsupported methods return 405 with `Allow: GET, POST, PUT, DELETE`. `SqliteRouteDao` gains `findByPublicPath` for the conflict checks. `RouterHandler` takes the route DAO and delegates non-health paths to `AdminRoutes`; `RouterService` owns the `RegistryDatabase` and closes it with the HTTP server. This task lands before the M1.4 token-auth middleware (T1.4.2, #23), so the admin endpoints have no token check yet and rely on the default loopback bind; token auth will wrap them in T1.4.2 as the issue allows.
