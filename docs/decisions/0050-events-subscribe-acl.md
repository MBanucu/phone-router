---
title: Events subscribe and per-service ACL (T2.2.1)
description: "GET /_events upgrades to WebSocket behind the bearer token; a subscribe message is checked per service against the caller's gadget-owned services."
status: accepted
date: 2026-12-18
tags: [events, websocket, acl, auth]
type: decision
---

# Events subscribe and per-service ACL (T2.2.1)

`core.events.EventsEndpoint` serves `GET /_events`. Non-GET gets `405` with `Allow: GET`; the upgrade reuses `WebSocketHandshake` (non-upgrade or wrong version `426`, missing key `400`). Token auth stays on the existing `TokenAuth` `/_events` prefix (`401` + `WWW-Authenticate: Bearer` before the handshake). `TokenAuth` now shares `core.auth.BearerToken` with the other handlers instead of keeping its own header parser.

The first text message is the subscribe request `{services:[...]}` (`core.events.SubscribeMessage`; required non-empty array of non-blank names, deduplicated; continuation frames reassembled). Malformed JSON or invalid fields get `{"type":"error","code":"bad_request","reason":"..."}` then close `1002`; a binary subscribe gets `bad_request` then close `1003`. Unknown JSON fields (for example `since`) are ignored until replay lands (T2.2.4).

Per-service authorization is the `core.events.ServiceAcl` port: `allowedServices(bearerToken)` returns the services the token may watch. The production implementation `GadgetServiceAcl` hashes the token (SHA-256) and selects services whose current endpoint is owned by a gadget row with that `token_hash`. An unknown token, or a token with no gadget, gets an empty set. If any requested service is not allowed, the whole subscription is refused with `{"type":"error","code":"forbidden","service":"<service>","reason":"service not allowed: <service>"}` and close `1008` (Policy Violation); there is no partial subscribe. An allowed subscription gets `{"type":"subscribed","services":[...]}` and the connection stays open for ping/pong and close; snapshots and event pushes follow in T2.2.2+.

The phone admin token in `settings` prefs has no gadget identity yet, so it is refused until gadget token management wires per-gadget credentials to the socket. `scripts/verify-events-subscribe.py` checks 401 without a token, 101 with a token, and the forbidden refusal with close 1008 (plus an allowed subscription when `--authorized-service` is passed).

Alternatives: broadcasting the whole registry was rejected (an endpoint is a capability, never global); partial subscription was rejected (a subscriber should learn nothing about services outside its ACL); route `auth` mode was rejected as the ACL source because it describes browser access, not subscriber identity.
