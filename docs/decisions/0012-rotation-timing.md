---
title: Rotation timing
description: "Provider lifetime table (Pinggy 60 min, Serveo 10 min, others no fixed lifetime) and acquisition at max(T-5 min, 85% of T), leaving 15% (capped at 5 min) for health check, flip and ACK."
status: accepted
date: 2026-12-18
tags: [tunnels, rotation]
type: decision
---

# Rotation timing

`core.tunnel.ProviderLifetimeTable` is the provider lifetime table plus the acquire-time formula for rotation. Fixed free-tier lifetimes: Pinggy 60 minutes (HTTP and TCP) and Serveo 10 minutes; Cloudflare Quick, localhost.run, bore, zrok, Tailscale Funnel and ngrok-direct publish no fixed lifetime, so the table returns an empty lifetime and no expiry-driven acquire deadline for them. Implemented runners are checked against the table in `ProviderLifetimeTableTest` so capabilities and the table cannot drift.

For a lifetime `T`, a replacement is acquired after `max(T - 5 min, 85% of T)` elapsed since issue, equivalently `T - min(5 min, 15% of T)`. The 85% point is the midpoint of the open decision's 80-90% range: long tunnels (more than 33 min 20 s) acquire 5 minutes before expiry, shorter ones acquire at 85% and keep the last 15% for the health check through the new tunnel, directory flip and ACK handover (ACK deadline stays `T - 1 min`, decision 0003). Examples: 60 min -> 55 min, 10 min -> 8 min 30 s, 2 min -> 1 min 42 s, 24 h -> 23 h 55 min. `acquireAt(issuedAt, lifetime)` returns the epoch-millis instant; it rejects null, zero or negative lifetimes and negative issue times. No fixed lifetime leaves rotation scheduling to explicit policy rather than inventing an expiry here.

Alternatives: picking 80% (rejected: longer overlap, shorter remaining margin) or 90% (rejected: less time for health check and ACK before expiry); deriving lifetimes only from capabilities (rejected: the table must cover providers not yet implemented and feed rotation scheduling before a plugin starts); giving no-expiry providers a fabricated lifetime (rejected: conflicts with their advertised capabilities; the supervisor's 24 h endpoint expiry fallback remains separate).
