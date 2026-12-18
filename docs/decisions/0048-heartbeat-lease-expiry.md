---
title: Heartbeat and lease expiry (T2.1.4)
description: "Heartbeat {service, generation, health} renews the active lease; expired leases are withdrawn so resolve returns 404."
status: accepted
date: 2026-12-18
tags: [agent, lease, protocol]
type: decision
---

# Heartbeat and lease expiry (T2.1.4)

`core.agent.HeartbeatMessage` parses `{service, generation, health}` (non-blank service, generation at least 1, known `EndpointHealth` wire value) and serializes the same object.

`core.agent.LeaseHeartbeat` renews the lease of the endpoint at the heartbeat's generation. It sets `leaseExpiresAt` to now + lease window (default `ManifestAdmission.DEFAULT_LEASE_MILLIS`, 15 minutes; clock and window injected for tests) and stores the reported health. `SqliteEndpointDao.renewLease` applies both in one fenced SQL update (`WHERE service = ? AND generation = ? AND lease_expires_at > ?` via `core.registry.LeaseUpdate`), so an unknown service, a stale generation, or an already-expired lease returns `Optional.empty` and leaves the row unchanged. A late heartbeat cannot revive an expired lease.

`core.agent.LeaseExpiry` withdraws endpoints whose lease expired at or before now through `SqliteEndpointDao.withdrawExpired(now)` (`DELETE FROM endpoints WHERE lease_expires_at <= ?`) and returns the number removed. Because the endpoint row is deleted, `GET /_resolve/<service>` returns 404 after expiry even if the tunnel is still up.

Transport-free core, like T2.1.3; the WSS message wiring lands with the agent transport. Alternatives: extend the lease on any heartbeat without checking expiry (rejected because it revives an expired lease); keep expired rows and filter at lookup (rejected because a periodic sweep must withdraw ownership and later emit retire events).
