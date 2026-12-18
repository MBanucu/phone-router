---
title: Register endpoint message flips the registry (T2.1.3)
description: "Admitted gadget registers {service, provider, endpoint, expiresAt, candidates[]}; registrar builds the endpoint from the lease and flips the registry so /_resolve returns it."
status: accepted
date: 2026-12-18
tags: [agent, protocol]
type: decision
---

# Register endpoint message flips the registry (T2.1.3)

History: originally recorded as decision `0047` (duplicate number shared with [Agent WSS upgrade + echo (T2.1.1)](0047-agent-wss-upgrade.md)); renumbered to `0100` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.agent.RegisterEndpointMessage` parses the agent message `{service, provider, endpoint, expiresAt, candidates[]}`. Service and endpoint must be non-blank, `provider` must be a known `TunnelProvider` wire value, `expiresAt` must be positive, and `candidates` is required (may be empty); every candidate uses the existing `Candidate` record (`Candidate.fromObject` is now public). `toJson` writes the same fields in the same order.

`core.agent.AdmittedAgent` groups what admission already established for a connection: `{gadget, tunnelOwner, lease}`. `core.agent.EndpointRegistrar` takes a `RegisterEndpointMessage` plus an `AdmittedAgent`, builds an `Endpoint` proposal, and calls `SqliteEndpointDao.flip`, which assigns the next generation and writes the `register` audit row in the same transaction.

Proposal mapping: `gadget` and `tunnelOwner` from the admitted agent, `generation` = lease generation (so a stale lease is rejected by `StaleGenerationException`), `issuedAt` = clock now, `leaseExpiresAt` = lease `rotateBy`, `health` = `unknown`, `fallback` = empty, `candidates` from the message. An `expiresAt` not after `issuedAt` fails fast in the `Endpoint` constructor. The WSS `/_agent` transport (T2.1.1) supplies the message and `AdmittedAgent` when it lands.

Alternatives: taking the gadget from the message (rejected because gadget identity comes from the authenticated token); taking generation from the clock or store only (rejected because the lease generation is the fencing token); letting the registrar advance generation itself (rejected because `flip` owns generation assignment and stale fencing).
