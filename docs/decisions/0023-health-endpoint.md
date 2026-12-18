---
title: Health endpoint (T1.2.5)
description: "GET /_health returns JSON ok/version from core.AppInfo.VERSION; other methods and paths 404."
status: accepted
date: 2026-12-18
tags: [http, health]
type: decision
---

# Health endpoint (T1.2.5)

`GET /_health` returns `application/json; charset=utf-8` with `{"ok":true,"version":"1.0"}`; the version comes from `core.AppInfo.VERSION` (matching the manifest and build versionName `1.0`). Other methods and unknown paths still return 404 text.
