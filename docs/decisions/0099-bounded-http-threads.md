---
title: Bounded HTTP connection threads
description: "HttpServer runs a fixed pool capped at 64 workers; over-cap connections get 503 Service Unavailable."
status: accepted
date: 2026-12-18
tags: [http, hardening]
type: decision
---

# Bounded HTTP connection threads

History: originally recorded as decision `0047` (duplicate number shared with [Agent WSS upgrade + echo (T2.1.1)](0047-agent-wss-upgrade.md)); renumbered to `0099` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.http.HttpServer` uses a `ThreadPoolExecutor` with `MAX_CONNECTIONS = 64`
worker threads, a `SynchronousQueue`, daemon `http-connection-N` threads, and a
30 s idle timeout (`allowCoreThreadTimeOut`). Connections accepted beyond the
cap are rejected without queuing and get `503 Service Unavailable` with
`Connection: close`, so long-lived WSS connections from Epic 2 cannot grow
threads without bound. `close()` shuts the executor down with the accept
socket.

`scripts/load_test.sh` holds 80 slow connections against a running
phone-router, checks that `http-connection-*` threads in
`/proc/<pid>/task/*/comm` stay at or below 64, and that an over-cap request
gets 503.

Rationale: thread-per-connection was unbounded and would let slow clients or
long-lived WebSockets exhaust the phone. A fixed pool with immediate rejection
fails fast and keeps memory predictable. Alternatives: an unbounded
`LinkedBlockingQueue` with a fixed pool (would accept unlimited sockets and
hide saturation), or a semaphore around thread creation (still allocates
sockets and makes the rejection path less clear).
