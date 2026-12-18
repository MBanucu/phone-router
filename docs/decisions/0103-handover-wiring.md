---
title: Handover wiring to events and registry flip/retire (T2.3.3)
description: "HandoverCoordinator flips the registry with the old endpoint as fallback, announces the handover over /_events, collects endpoint.ack frames from subscribers, retires the old endpoint, and publishes endpoint.retired."
status: accepted
date: 2026-12-18
tags: [handover, events, registry, protocol]
type: decision
---

# Handover wiring to events and registry flip/retire (T2.3.3)

History: originally recorded as decision `0062` (duplicate number shared with [Coverage gate in test.sh and CI (#189)](0062-coverage-gate.md)); renumbered to `0103` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.handover.HandoverCoordinator` wires the pure `HandoverStateMachine` to the registry and events. `start(HandoverRequest, now)` snapshots the connected subscribers for the service from `EventHub` (`subscribersFor`), flips `SqliteEndpointDao` to the replacement endpoint at `current + 1` with the old endpoint as `fallback`, and publishes the committed `endpoint.changed` event with `handoverId`, `reason`, `ackRequired` (true only when retirement waits for the ACK barrier) and `ackDeadline`. `HandoverRequest` carries service, replacement endpoint, reason, mode, ack deadline and drain grace.

Subscribers ACK over their `/_events` WebSocket: `EventsEndpoint` records each connection's `EventHub` subscription id and kind (`ACK_CAPABLE` for events sockets, `PULL_ONLY` for SSE), accepts `{"type":"endpoint.ack","handoverId","service","activeSessionsOnOld"}` (`EndpointAck`) text frames after subscribe, and routes them to `HandoverCoordinator.acknowledge(subscriberId, ack, now)`. Stale or mismatched handover ids and services are ignored. Pull-only subscribers are in the snapshot but never required.

Retirement clears the old endpoint fallback on the fenced new generation (`SqliteEndpointDao.clearFallback`) and publishes `endpoint.retired` for the old generation with `reason`, `handoverId`, `ackRequired: false` and `missingSubscribers` when any. Time is passed by callers: `acknowledge` retires when the state machine is ready, and `sweep(now)` retires handovers whose drain grace or deadline arrived. Handover metadata is live-only on `EndpointEvent` (`HandoverNotice`); the replay log still stores the endpoint change only, since the barrier is in memory. `RouterHandler` owns the coordinator, shares it with `EventsEndpoint`, and exposes `handovers()` for the future rotation loop; `scripts/verify-handover.sh` drives two subscribers ACKing and a missing-ACKer deadline against a fixture server.

Alternatives: writing a second live-only event log table for handover metadata (rejected: the state machine is in memory so replay cannot resume a barrier); a separate ACK channel or admin endpoint (rejected: event subscribers already hold the `/_events` socket and the rotation loop calls the coordinator); treating a late ACK as a second retirement (rejected: retirement is idempotent and the handover is removed from the active map).
