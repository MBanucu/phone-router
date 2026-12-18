---
title: Registry export/import (T1.3.6)
description: "GET /_admin/export and POST /_admin/import upsert in one transaction; generations restored unchanged."
status: accepted
date: 2026-12-18
tags: [admin, registry]
type: decision
---

# Registry export/import (T1.3.6)

`GET /_admin/export` returns `{"routes":[...],"endpoints":[...]}` with routes sorted by name and endpoints by service, each entry in its existing `toJson()` form. `POST /_admin/import` accepts the same document and upserts routes by name and endpoints by service in one transaction, returning the resulting export JSON. Import never deletes entries missing from the document, and keeps imported endpoint generations unchanged via `SqliteEndpointDao.restore` (administrative restore, not agent fencing). A `publicPath` owned by a different route returns 409; malformed or invalid JSON returns 400; other methods return 405. `RouterHandler` now takes the `SqlDatabase` port and builds both DAOs; `RegistryDatabase.database()` exposes it to `RouterService`. `Request.path()` centralizes query-string stripping for admin routing.
