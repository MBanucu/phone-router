---
title: Reconnect re-register and generation reconciliation (T2.1.5)
description: "Reconnect re-registers existing endpoints with their lease generation; unchanged tunnels keep their generation, only changed tunnels rotate, stale claims are rejected."
status: accepted
date: 2026-12-18
tags: [agent, protocol]
type: decision
---

# Reconnect re-register and generation reconciliation (T2.1.5)

When an agent reconnects after the phone was unreachable, its tunnels keep serving. The agent re-sends its `RegisterEndpointMessage` with the `AdmittedAgent` lease it already holds (generation unchanged from the last admission), and `core.agent.ReconnectReconciler` reconciles that claim against the stored registry row instead of calling `EndpointRegistrar.register`/`flip`, which would advance every service's generation on reconnect (mass rotation).

The reconciler compares the claim's generation (from the lease) with the stored endpoint and returns a sealed `ReconcileOutcome`:

- Same generation, same gadget, same tunnel identity (`provider`, `tunnelOwner`, `endpoint`): `EndpointKept` returns the stored row with no write and no audit entry; the generation stays unchanged.
- Same generation, same gadget, changed tunnel identity: `EndpointRotated` calls `SqliteEndpointDao.flip`, advancing only that service by one and writing its register audit entry.
- Same generation but a different gadget: `OwnershipConflictException` is thrown and the stored row stays unchanged (exactly one owner per generation).
- Claimed generation higher than stored, or no stored row (for example after lease expiry or a restored registry): `EndpointAdopted` stores the claimed endpoint unchanged at its claimed generation through `SqliteEndpointDao.adopt`, with a register audit entry.
- Claimed generation lower than stored: `StaleGenerationException` is thrown and the row is unchanged; the agent must adopt the phone's newer state.

Reconnecting a gadget with several services therefore keeps every matching generation, so no mass rotation happens; only a service whose tunnel actually changed advances. The core stays transport-free; WSS message wiring lands with the agent transport. `scripts/verify-reconnect.sh` drives a reconnect of two services against real SQLite (generations stay 2 and 1).

Alternatives: re-running admission and registration on reconnect (rejected because every service would get a new generation and rotate); resetting an absent row to generation 1 (rejected because it loses the live agent's fencing token); rejecting a higher claimed generation (rejected because a restored registry would stay behind the live tunnel).
