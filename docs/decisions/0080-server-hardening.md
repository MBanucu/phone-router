---
title: Server hardening for JSON depth, event delivery, webhooks and HTTP boundaries (#220)
description: "Cap JSON nesting at 64, bound and defer per-subscriber event queues with subscribe-before-replay dedupe, pin webhook sockets to resolved public addresses without redirects, and enforce parser deadlines, per-identity caps, WS idle ping and revocation socket closure."
status: accepted
date: 2026-12-18
tags: [server, http, json, events, webhook, ssrf, security, concurrency]
type: decision
---

# Server hardening (#220)

`core.json.Json` now rejects documents nested deeper than 64 containers with
`JsonException` instead of recursing into `StackOverflowError`; the error names
the depth limit and the parse offset. Request handlers see a normal runtime
exception rather than an uncaught `Error`.

`EventHub` holds a bounded per-subscriber queue (64 pending events, drop on
overflow) and delivers each subscriber from its own daemon writer thread, so a
slow WebSocket/SSE client cannot block endpoint flips, handovers or other
subscribers. Publishers wait at most 100 ms for an idle subscriber to accept a
fast delivery, preserving prompt ordering without letting a blocked peer stall
the flip path. `EventsEndpoint` and `SseEndpoint` register a deferred subscriber
before replaying missed events, then activate it after writing the
`subscribed` ack, snapshot and replay, dropping queued live frames whose `seq`
was already replayed. Revoking a gadget closes every live subscription owned by
its token hash through the hub and closes the underlying socket, and SSE
keep-alive wakes immediately on revocation. `WebhookNotifier` also publishes on
a bounded daemon worker pool (4 workers, 64 queued tasks, drop on overflow), so
a slow webhook receiver cannot block flips or handovers. Event-log sequence
numbers come from the atomic `INSERT ... RETURNING id` statement instead of a
separate lookup by service/generation/type.

`HttpServer` runs headers/body parsing through a `DeadlineInputStream` with an
absolute 5 s request deadline on top of the 5 s per-read timeout, caps active
connections at 16 per client identity (`ClientIdentity.of`) in addition to the
64-worker global cap, reuses the same `BufferedInputStream` for WebSocket
frames after the upgrade (coalesced first frames are preserved), and gives
WebSockets a 30 s idle timeout that sends a ping and closes with 1001 when no
pong/frame arrives. The HTTP parser rejects `Transfer-Encoding` (501), rejects
duplicate `Content-Length` headers regardless of case (400), validates token
header names and control-free values, and normalizes header names to lowercase.

`WebhookTargetGuard.resolveAllowed` resolves once, checks all resolved
addresses against complete non-public ranges (including documentation,
benchmarking, `6to4`, NAT64, discard and IPv4-translated ranges), and returns an
`AllowedTarget`; `WebhookDelivery` resolves once per delivery and
`WebhookPoster` connects directly to the pinned address with Host/SNI/hostname
verification for HTTPS while parsing the first response status only, so
redirects are never followed. Session cookies now include `Secure`.

Alternatives: leaving JSON depth uncapped and catching `StackOverflowError` was
rejected because it still burns stack; dispatching each event synchronously or
on an unbounded executor was rejected because a stalled peer still exhausts
memory or workers; filtering replay after subscribe by a global sequence high
water mark was rejected because it would drop live events for services with no
cursor, so exact replayed sequence dedupe is used; re-resolving DNS in
`HttpURLConnection` was rejected because of the check/connect TOCTOU, so the
socket connects to the guard-resolved address directly.
