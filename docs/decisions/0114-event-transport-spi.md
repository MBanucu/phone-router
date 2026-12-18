---
title: EventTransport SPI, built-in transport plugins and per-subscription selection (#196)
description: "Existing WSS, SSE, webhook and pull event delivery become interchangeable EventTransport plugins behind a registry and ordered fallback strategy, selected per subscription where the protocol allows without changing ACL, privacy or queue behavior."
status: accepted
date: 2026-12-18
tags: [events, transport, spi, registry, strategy]
type: decision
---

# EventTransport SPI, built-in transport plugins and per-subscription selection (#196)

History: originally recorded as decision `0086` (duplicate number shared with [Agent candidate probing and short negative cache (#95)](0086-agent-candidate-probing.md)); renumbered to `0114` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.events.EventTransport` is the event-delivery SPI: `kind()` returns an `EventTransportKind` (`wss`, `sse`, `webhook`, `pull`), `capabilities()` returns `EventTransportCapabilities {push, deliveryReceipts, ackCapable, description}`, and `rejection(EventTransportRequest {requireDeliveryReceipts})` returns why a transport cannot serve a subscription or empty when viable. `ackCapable` requires `deliveryReceipts`; `subscriberKind()` maps `ackCapable` to handover `ACK_CAPABLE` and everything else to `PULL_ONLY`, so delivery receipts remain the source of the ACK set without changing which subscribers block a handover.

`EventTransportRegistry` resolves transports by kind (`find`/`require`), rejects null/duplicate transports and missing capabilities, lists transports by wire value and renders `EventTransportCapabilityTable` markdown (`| Transport | Push | Receipts | ACK | Description |`). `BuiltInEventTransports.registry()` registers the four existing transports as plugins without adding a transport or changing behavior: `WssEventTransport` wraps `/_events` live push and `endpoint.ack` receipts (`push`/receipts/`ackCapable`), `SseEventTransport` wraps the read-only ticketed `/_events/sse` stream (`push`, no receipts), `WebhookEventTransport` wraps HMAC-signed public-only webhook POSTs (receipts from 2xx, not `ackCapable` so webhooks stay out of the required ACK set), and `PullEventTransport` wraps on-demand `/_resolve` lookups and replay cursors.

`EventTransportStrategy {transports}` is the per-subscription ordered fallback chain; its default is `wss -> sse -> webhook -> pull`, JSON is `{"transports":["wss","sse",...]}`, and empty/duplicate/unknown lists fail fast. `EventTransportSelector` walks the chain, skipping transports that are unavailable for the current connection, unregistered, or rejecting the request; a throwing plugin rejection fails closed as a skipped transport. `EventTransportSelection {viableTransports, reason}` reports viable transports in fallback order and a reason such as `selected wss; skipped sse (unavailable)`.

Per-subscription configuration is optional where the wire protocol allows it: `SubscribeMessage` accepts an optional `transports` list on `/_events` and the SSE query accepts `transports=wss,sse`; omitted values default to the full chain. Each endpoint selects only among the transport it serves, so a client using the same fallback chain picks WSS on `/_events` and SSE on `/_events/sse`, while a chain that excludes the connected transport fails closed (WSS `bad_request` + close 1002, SSE HTTP 400). Existing subscribe messages, per-service ACLs, private-address filtering, bounded subscriber/webhook queues and replay/snapshot behavior are unchanged. `RouterHandler` wires the registry into `EventsEndpoint` and `SseEndpoint` and exposes it via `eventTransports()`; `RouterService` constructs `BuiltInEventTransports.registry()` in production.

Alternatives: adding a new transport for this issue (rejected: all four already exist; the task is interchangeability); making webhook receipts `ackCapable` immediately (rejected: it would add webhook services to the handover required set, a behavior change); selecting a transport server-side without per-subscription config (rejected: the subscriber's network decides which wire transport it can open); hardcoding the fallback order inside each endpoint (rejected: selection and capability filtering belong to the shared strategy/selector).
