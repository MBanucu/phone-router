---
title: Event replay log and since resume (T2.2.4)
description: "Endpoint flips append endpoint.changed to a bounded SQLite replay log in the flip transaction; a reconnect with since:{service:generation} replays the missed events."
status: accepted
date: 2026-12-18
tags: [events, replay, sqlite]
type: decision
---

# Event replay log and since resume (T2.2.4)

`RegistrySchema` adds the `event_log` table (`id INTEGER PRIMARY KEY AUTOINCREMENT`, `occurred_at`, `event_type`, `service`, `generation`, `payload`). `core.events.SqliteEventLog` implements the `core.events.EventReplay` port. The autoincrement `id` is the event `seq`; the payload is the stored `Endpoint` JSON.

`SqliteEndpointDao.flip` records one `endpoint.changed` entry in the same transaction as the endpoint write and register audit row, so a generation can never advance without its event and an event is never logged for a rolled-back flip. Each append prunes the log to the latest 1000 events within 24 hours (`DEFAULT_MAX_EVENTS`, `DEFAULT_RETENTION_MILLIS`); the constructor takes both limits so tests can use a smaller window. Snapshot fallback beyond that window is T2.2.5.

The subscribe message accepts an optional `since` object mapping service name to the last generation the client applied: `{services:[...], since:{svc:generation}}`. Names must be non-blank and values non-negative integers; malformed `since` gets the existing `bad_request` error and close 1002. `SubscribeMessage` keeps an empty map when `since` is absent.

After the `subscribed` acknowledgement and its snapshot frame, `EventsEndpoint` replays, in `seq` order, the logged events for each subscribed service whose generation is greater than its `since` value. Services without a `since` entry replay nothing because the snapshot is their full-state answer; events for services outside the subscription are never read. Each replayed frame carries `{type, service, generation, endpoint, provider, issuedAt, expiresAt, health, fallback?, candidates, seq}` and omits endpoint internals (`gadget`, `tunnelOwner`, `leaseExpiresAt`), matching the lookup view. `RouterHandler` wires `SqliteEventLog` into `EventsEndpoint`; `RegistryDatabase` moves to version 4 so existing installs add the table on upgrade.

Alternatives: resuming by `seq` cursor was rejected because the wire subscribe contract is `{svc:generation}` and clients fence by generation anyway; replaying the whole log when `since` is omitted was rejected because a fresh subscriber needs the snapshot, not stale transitions; an unbounded log was rejected because storage must stay bounded (1000 events / 24 h); recording events in an in-memory queue was rejected because a process restart would lose missed events. Push on flip (#45) is a separate task; the snapshot from #44 already precedes replayed events on the wire.
