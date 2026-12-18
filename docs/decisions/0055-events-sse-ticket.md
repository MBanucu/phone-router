---
title: SSE events variant with short-lived ticket (T2.2.6)
description: "GET /_events/sse streams snapshot, replay and new events over Server-Sent Events; a single-use 60 s ticket issued by POST /_events/ticket replaces the bearer header."
status: accepted
date: 2026-12-18
tags: [events, sse, auth]
type: decision
---

# SSE events variant with short-lived ticket (T2.2.6)

History: number `0055` was also used by [Handover state machine (T2.3.2)](0101-handover-state-machine.md), recorded alongside this decision; that record was renumbered to `0101` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.events.SseTicketStore` keeps random 32-byte URL-safe tickets in memory. Each ticket is bound to the authenticated bearer token, expires after 60 seconds (`DEFAULT_TTL_MILLIS`), and redeems once: `redeem` removes the ticket and returns the token only when the ticket is known and not expired. Nothing is stored at rest.

`POST /_events/ticket` sits behind the bearer `TokenAuth` middleware and returns `200` with `{"ticket":"...","expiresAt":<epoch ms>}` and `Cache-Control: no-store`; other methods get `405 Allow: POST`. `GET /_events/sse?ticket=...&service=<name>&since=<service>:<generation>` opens the read-only stream. `TokenAuth` skips the bearer header only for the exact path `/_events/sse` because `EventSource` and curl cannot set request headers on the stream; the endpoint itself redeems the ticket (`401` when missing, unknown, used or expired), parses repeated `service` and `since` query parameters into the same `SubscribeMessage` validation as WebSocket subscribe (`400` when malformed), and checks the same per-service `GadgetServiceAcl` against the ticket's bearer token (`403` when a service is not owned).

The response is `200 text/event-stream; charset=utf-8` with `Cache-Control: no-cache` and `X-Accel-Buffering: no`. `core.http.StreamHandler`, `Response.streaming` and an `HttpServer` streaming branch send the head without `Content-Length` or `Connection: close` and run the handler on the same socket. The stream computes the replay result, writes `event: snapshot` with the snapshot JSON first (marked `resync: true` for a service whose `since` cursor fell below the replay window, same as the WebSocket endpoint), registers a subscription on the shared `EventHub`, and then replays missed events for services with a `since` cursor as `id: <seq>`, `event: <type>`, `data: <json>` frames in `seq` order. A service without a `since` cursor gets no replay, so only newer events stream. Live flips arrive through the hub as the same SSE frame shape; writes are serialized on the output stream. A `: keep-alive` comment goes out every 15 seconds; a closed client ends the hub subscription and the handler on the next write. `RouterHandler` shares one `EventHub` between the endpoint DAO, `EventsEndpoint` and `SseEndpoint`.

`scripts/verify-events-sse.sh` issues a ticket with curl, streams with `curl -N` and asserts the snapshot and an `endpoint.changed` event appear.

Alternatives: a long-lived token in the query string was rejected because URLs leak into shell history and logs; reusing the browser session cookie was rejected because curl and non-browser clients have no cookie login; a separate SSE poller over the replay log was rejected because `EventHub` already fans out committed flips and the replay log covers missed ones; a fixed `Content-Length` response was rejected because the stream stays open.
