---
title: Manifest admission and tunnel lease (T2.1.2)
description: "Agent manifest admission: phone-managed remote upstream refused; lease {leaseId, generation, rotateBy} or refusal reply."
status: accepted
date: 2026-12-18
tags: [agent, protocol]
type: decision
---

# Manifest admission and tunnel lease (T2.1.2)

History: originally recorded as decision `0046` (duplicate number shared with [Directory login (T1.4.4)](0046-directory-login.md)); renumbered to `0098` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.agent.AgentManifest` parses the manifest `{service, tunnelOwner, prefer[], constraints, upstream}`. Omitted optional fields default to `tunnelOwner = supervised`, empty `prefer`, and empty `constraints`. Provider names in `prefer` must be known `TunnelProvider` wire values; blank service/upstream and non-object `constraints` fail fast. `JsonObject` gains `optionalStringList` and `optionalObject` for these fields.

`core.agent.ManifestAdmission` takes a manifest plus the service's current generation (0 when no endpoint exists) and returns a sealed `AdmissionDecision`:

- `LeaseIssued(TunnelLease)` with `leaseId` (UUID), `generation = currentGeneration + 1`, and `rotateBy = now + leaseMillis`. Default lease window is 15 minutes; clock, lease-id supplier, and duration are injected for tests.
- `AdmissionRefused(reason)` when a phone-managed owner (`supervised` or `phone`) declares a remote upstream. A phone-local upstream is a loopback host only (`localhost`, `127.0.0.0/8`, `::1`, with optional scheme, port, userinfo, path, or IPv6 brackets). `service` owners may use remote upstreams because the gadget owns its tunnel.

Decision JSON is symmetric: `{"admitted":true,"lease":{"leaseId":...,"generation":...,"rotateBy":...}}` or `{"admitted":false,"reason":"..."}`. `TunnelLease` also serializes on its own as `{leaseId, generation, rotateBy}`. The classes are transport-free; WSS `/_agent` (T2.1.1) wires them when it lands.

Alternatives: treating only `supervised` as phone-managed (rejected because `phone` also spawns tunnel clients on the phone); refusing remote upstreams for all owners (rejected because `service` owners run their own tunnels remotely).
