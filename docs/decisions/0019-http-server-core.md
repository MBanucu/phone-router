---
title: HTTP server core (T1.2.1)
description: "In-repo HTTP/1.1 server with zero dependencies, Connection: close, size limits and 5 s timeout."
status: accepted
date: 2026-12-18
tags: [http, server]
type: decision
---

# HTTP server core (T1.2.1)

In-repo HTTP/1.1 server in `dev.mbanucu.phonerouter.core.http` with zero dependencies: `ServerSocket`, thread per connection, `Request`/`Response`/`HttpServer.Handler`, and an internal parser for request line, headers and `Content-Length` body. For now every response is `Connection: close`, with limits of 16 KiB request headers, 1 MiB request bodies and a 5 s socket timeout.
