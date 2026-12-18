---
title: HTTP server in service (T1.2.4)
description: "RouterService binds HttpServer to 127.0.0.1 on the settings port (default 8787); manifest declares INTERNET."
status: accepted
date: 2026-12-18
tags: [http, android]
type: decision
---

# HTTP server in service (T1.2.4)

`RouterService` starts an `HttpServer` bound to loopback on the port from SharedPreferences (`settings` / `server_port`, default 8787; invalid stored values fall back to 8787 via `core.ServerSettings`). The server starts and stops with the service, is idempotent on repeated starts, and uses `core.RouterHandler`, which returns 404 text for unknown paths until routes and `/_health` land. The manifest declares `INTERNET` because Android blocks even loopback sockets without it (`EPERM`). The bind address is explicit IPv4 `127.0.0.1` because Android's `getLoopbackAddress()` returns IPv6 `::1`, which `adb forward` does not reach.
