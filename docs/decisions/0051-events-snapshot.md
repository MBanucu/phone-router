---
title: Events snapshot on subscribe (T2.2.2)
description: "Subscribe reply snapshot carries the current endpoint per subscribed service, sent before any pushed event."
status: accepted
date: 2026-12-18
tags: [events, protocol]
type: decision
---

# Events snapshot on subscribe (T2.2.2)

`core.events.EventSnapshot` builds the snapshot for a subscription from the current registry through `SqliteEndpointDao.findByService`. Requested services are validated (non-blank, non-empty) and deduplicated and sorted by name so output is deterministic. `core.events.ServiceSnapshot` pairs one requested service with its current `Optional<Endpoint>`; a requested service without a current endpoint is reported with `generation: 0` and no endpoint fields so clients drop stale cached endpoints.

Wire format is one text message, sent right after the `subscribed` ack and before any pushed event:

`{"type":"snapshot","services":[{"service":"herdr","generation":1,"endpoint":"https://herdr.example","provider":"cloudflare-quick","issuedAt":...,"expiresAt":...,"health":"healthy","fallback":"...","candidates":[...]}]}`

Each present entry carries the same lookup fields as `GET /_resolve/<service>` (service, provider, endpoint, generation, issuedAt, expiresAt, health, optional fallback, candidates) and omits internals (`gadget`, `tunnelOwner`, `leaseExpiresAt`), so the snapshot stays a capability view. An absent entry is `{"service":"notes","generation":0}`.

The snapshot reads only the subscribed services, so a mixed registry never leaks other services; the per-service ACL (T2.2.1) authorizes the subscription before the snapshot is built. `EventsEndpoint` sends this snapshot frame immediately after the `subscribed` ack and before awaiting or forwarding any event, so the subscriber's first data frame is the snapshot. `scripts/verify-events-subscribe.py` asserts that snapshot frame after the ack.

Alternatives: one frame per service (rejected because a single frame makes "snapshot first" atomic and keeps subscription state in one message); omitting absent services (rejected because a subscriber cannot tell absence from a filtered service); including internals (rejected because events are capability views and resolve already strips them).
