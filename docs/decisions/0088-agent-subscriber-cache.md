---
title: Go subscriber daemon, services cache file and handover ACK (#96)
description: "phone-router-agent daemon subscribes configured services on /_events, maintains an atomic 0600 token-free cache file, applies only generation-monotonic endpoint changes, ACKs handovers after cache fsync, reconciles reconnect snapshots and falls back to /_resolve polling while WSS is down."
status: accepted
date: 2026-12-18
tags: [agent, go, events, cache, handover, security]
type: decision
---

# Go subscriber daemon, services cache file and handover ACK (#96)

History: number `0088` was also used by [Go agent heartbeats, deadline/command rotation and supervised orders (#91)](0115-agent-heartbeat-rotation.md), recorded alongside this decision; that record was renumbered to `0115` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`agent/subscriber` implements the Go subscriber daemon (`phone-router-agent
daemon [--cache FILE]`, default `$XDG_CACHE_HOME/phone-router/services.json`
or `~/.cache/phone-router/services.json`). The daemon dials
`<directoryUrl>/_events` with the gadget bearer token (TLS-required `wss`
unless the host is loopback/private/local per the config rules), sends
`{"services":[...],"since":{<service>:<cachedGeneration>}}` for the services
in config, requires the `subscribed` echo and one `snapshot` before any live
event, and rejects malformed, unknown or unsubscribed frames fail-closed.
Server error frames, protocol/policy closes, 401/403/400 handshakes and
cache write failures stop the daemon; transport drops, 404/408/429 and 5xx
reconnect with the existing 1 s to 30 s jittered backoff.

The cache file is a versioned JSON document (`version: 1`, `updatedAt`,
`services` map keyed by service) containing only public lookup fields
(service, provider, endpoint, generation, issuedAt, expiresAt, health,
fallback, candidates). The bearer token is never passed to the cache layer
or written to disk. Mutations are persisted by writing a 0600 temp file in
the target directory, `fsync`ing it, renaming it over the cache file and
`fsync`ing the directory before the in-memory state changes; failed persists
leave the previous file and memory untouched. `LoadCache` validates the
document strictly (size/version/entry bounds, service keys, lookup fields)
and serves unexpired entries with `age`, `stale` and warning text once the
configured freshness window passes; entries past `expiresAt` fail closed and
are excluded. The daemon logs the stale-cache warning on startup.

Generation fencing is monotonic for applied flips: `endpoint.changed` applies
only when the event generation is strictly greater than the cached
generation; `candidates.changed` applies on a newer generation or a same
generation whose fields differ; stale or duplicate events are ignored
without rewriting the cache and without sending any ACK. Snapshots reconcile
reconnects: a higher generation replaces, an equal generation updates changed
fields, a lower positive generation is ignored, and generation `0` drops the
service from the cache (with one cache write per changed snapshot). Retired
events remove an equal-generation entry or clear a matching fallback on a
newer entry. Reconnect subscribe frames carry the cached generations as
`since` so the server can replay missed events after the snapshot.

Handover ACK is emitted only after the cache mutation is durably persisted:
when an applied event carries `handoverId`, the daemon writes the exact Java
`EndpointAck` schema `{"type":"endpoint.ack","handoverId":...,
"service":...,"activeSessionsOnOld":0}` on the same `/_events` socket and
logs `ack service=<name> handoverId=<id>` (never the token). Duplicate or
old-generation events never send an ACK, so a stale flip cannot regress the
local cache or acknowledge a handover it did not apply.

While WSS is unavailable and during reconnect backoff, the daemon polls
`GET /_resolve/<service>` with the same bearer token at the poll interval
(default 5 s). Pulled lookups obey the same monotonic generation rules and
update the cache; 404/transport errors keep the last cached entry (still
served only until `expiresAt`). Pull has no handover metadata, so it never
sends `endpoint.ack`; 401/403 remains terminal fail-closed. All reads never
block on disk I/O: cache mutations serialize on a write mutex while readers
copy state under a short read lock.

Tests in `agent/subscriber/subscriber_test.go` use `httptest` fake
directories speaking the real `/_events` protocol: flip updates the cache
to generation 2 with mode 0600/no token before the `endpoint.ack` frame
arrives, duplicate/stale/old generations are ignored without ACKs and the
cache stays at the newest endpoint, reconnect sends `since`, reconciles a
newer snapshot, absent `generation: 0` drops entries and lower snapshots are
ignored, pull fallback repeatedly polls `/_resolve` while WSS returns 503,
stale unexpired cache serves with an age warning while expired entries fail
closed, and stale cache warnings fire at daemon startup.
`agent/cmd/phone-router-agent/main_test.go` drives the real CLI daemon path
and asserts the ACK appears in daemon output after the cache update with no
token leakage.

Alternatives: trusting server order without generation fencing (rejected:
duplicate/replayed or hostile old events could regress cache and fake ACK);
ACKing before fsync (rejected: a crash could lose the applied endpoint after
the handover thought it was applied); writing the cache directly in place
(rejected: partial writes corrupt launchers); serving expired cache entries
(rejected: a dead directory must not keep routing traffic to expired
tunnels; stale-but-unexpired entries carry an explicit age warning); making
`/_events` failure terminal immediately (rejected: #196 defines pull as the
fallback transport; noisy networks should still resolve); embedding the
token in the cache for launcher convenience (rejected: cache is readable by
other local processes and must never hold secrets); wiring the subscriber
into the default agent connection (rejected for now: #96 is its own daemon
mode so launchers can run it independently of tunnel supervision #90/#91).
