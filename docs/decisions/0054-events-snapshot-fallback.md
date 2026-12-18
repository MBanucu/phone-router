---
title: Snapshot fallback beyond replay window (T2.2.5)
description: "A since cursor below the replay window skips partial replay and marks the service's snapshot entry with resync:true."
status: accepted
date: 2026-12-18
tags: [events, replay, snapshot]
type: decision
---

# Snapshot fallback beyond replay window (T2.2.5)

`RegistrySchema` adds the `event_log_floor` table (`service TEXT PRIMARY KEY`, `generation INTEGER`), one row per service holding the highest generation whose `endpoint.changed` entry was pruned from `event_log`. `SqliteEventLog` raises that floor before each prune deletes rows, for both the 24 h age cut and the 1000 event count cut, inside the flip transaction that triggered the append. `RegistryDatabase` moves to version 5 so existing installs add the table on upgrade.

`EventReplay.replay(services, since)` now returns a `ReplayResult` with the replayed `events` and the `resyncServices` whose cursor is older than the replay window. For a service with a cursor below its floor, the log returns no events for that service and lists it in `resyncServices`; cursors at or above the floor replay all events with generation above the cursor normally, and other services in the same subscription still replay. Services without a `since` entry never resync because the snapshot is their full state.

`EventsEndpoint` passes `resyncServices` to `EventSnapshot.current(endpoints, services, resyncServices)`. `ServiceSnapshot` carries a `resync` flag, serialized as `"resync":true` only when set, so a service that fell behind the window gets its current snapshot entry marked for resync and no partial replay events. The subscriber uses the snapshot (which already carries the current generation and endpoint) and knows that the missed events are not coming.

Alternatives: replaying whatever events remain was rejected because a partial gap looks complete to the client; inferring gaps from generation jumps was rejected because adopt can skip generations without missing events; closing the socket with an error was rejected because the snapshot is already the current answer and the subscription can continue; keeping the floor in memory was rejected because a process restart would lose it and replay would look complete when it is not.
