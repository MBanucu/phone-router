---
title: Push endpoint.changed on flip (T2.2.3)
description: "A committed flip publishes the logged endpoint.changed event to subscribed clients watching that service; the /_events socket forwards it live."
status: accepted
date: 2026-12-18
tags: [events, protocol, agent]
type: decision
---

# Push endpoint.changed on flip (T2.2.3)

`core.events.EventHub` is the per-service live fan-out of `EndpointEvent`s. `subscribe(Set<String> services, EventSink sink)` returns an idempotent `AutoCloseable` subscription; `publish(EndpointEvent)` serializes `event.toJson()` once and sends only to subscriptions watching that service. `EventHub` implements `core.events.EndpointEventPublisher`. A subscription whose sink throws `IOException` is removed so a dead client does not stop delivery to the others; `close()` removes it from every service. Subscriber lookups copy the set under the map lock and send outside the lock; `WebSocketConnection.send` already serializes writes per connection.

`SqliteEndpointDao` takes an optional `EndpointEventPublisher` (default no-op) and calls it after the `flip` transaction commits with the `EndpointEvent` recorded in that transaction. `SqliteEventLog.recordEndpointChanged` now returns the stored event with its assigned `seq`, looked up by service, generation, and event type; the replay log schema and pruning are unchanged. Endpoint write, register audit row, and event log stay in one transaction, so subscribers never see an uncommitted or rolled-back event and a stale flip notifies nobody. Only `flip` publishes; `adopt`, revocation, and lease-expiry events land with their own protocol tasks.

`core.events.EventsEndpoint` takes the `SqliteEndpointDao`, the `EventReplay` port, and the `EventHub`. After the `subscribed` ack and the snapshot frame it registers the hub subscription and then replays missed events from the replay log, so a flip between snapshot and subscription is not lost; delivery is at-least-once and clients fence by generation and `seq`. Live frames use the same `EndpointEvent` wire format as replayed frames (`type`, `service`, `generation`, `endpoint`, `provider`, `issuedAt`, `expiresAt`, `health`, `fallback?`, `candidates`, `seq`; internals omitted), so a client cannot tell a live push from a replay. The subscription closes when the socket ends or errors. `RouterHandler` accepts an optional `EventHub` (defaults to a new one), builds its endpoint DAO with it, and passes the same hub to `EventsEndpoint`; the future agent WSS transport shares that hub so agent-driven flips reach subscribers.

`scripts/verify-events-push.sh` compiles a local fixture server (`EventsPushVerify`) with real HTTP, WebSocket, SQLite, and a local flip trigger; `scripts/verify-events-push.py` subscribes, triggers the flip, skips the snapshot frame, and receives `endpoint.changed` with generation 2.

Alternatives: a separate push-only event type without `seq`/`health`/`candidates` (rejected because live and replayed frames must match so clients can deduplicate and fence on `seq`); publishing inside the flip transaction (rejected because a rollback would still notify subscribers); registering live delivery after replay (rejected because a flip between snapshot/replay and subscription would be lost); broadcasting events to every connected socket (rejected because an endpoint is a capability and subscriptions are per-service); async per-subscriber queues (deferred: synchronous send is simple, though a slow subscriber can delay the publisher; a bounded queue can replace it when load requires).
