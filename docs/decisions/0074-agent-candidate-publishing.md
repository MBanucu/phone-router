---
title: Agent-registered shortcut candidates (#78)
description: "AgentCandidatePublisher stores agent-registered LAN/overlay candidates through the candidate publisher into the endpoint record so resolution returns them while preserving other sources' candidates."
status: accepted
date: 2026-12-18
tags: [shortcut, candidate, agent, endpoint, resolution]
type: decision
---

# Agent-registered shortcut candidates (#78)

`core.shortcut.AgentCandidatePublisher` connects agent-registered LAN/overlay candidates to the endpoint record read by `GET /_resolve/<service>`. `register(service, candidates[, now])` requires an existing endpoint for the service, validates the candidates through `AgentCandidateSource` (local kinds only, non-empty list), publishes their remaining-TTL offers through `CandidatePublisher` under the `agent` source kind, and stores the merged ranked result with `SqliteEndpointDao.updateCandidates(service, candidates)`. The update changes only the `candidates` column of the current endpoint, so the tunnel generation, lease and endpoint address stay unchanged. Candidates that were previously registered by the agent are replaced; candidates from other sources (for example a hotspot or tunnel candidate) stay in the list. `withdraw(service[, now])` removes the agent source's offers and the previous agent candidates from the endpoint, returning empty when there was nothing to withdraw or no endpoint exists.

Resolution still reads the endpoint record, so authorized callers see the stored LAN/overlay candidates in shortcut rank order and unauthorized callers keep their existing local-candidate filter. Candidate-only changes deliberately do not emit an event yet; event publication for candidate changes belongs with the candidate publisher wiring in #77.

Alternatives: sending agent candidates only in `RegisterEndpointMessage` (rejected: candidates could not change without flipping the tunnel generation and re-registering the endpoint); storing agent candidates only in the in-memory `AgentCandidateSource` (rejected: resolve would not see them and restart would lose them); replacing the whole candidate list on update (rejected: it would drop candidates discovered by phone-side sources); adding a way to register candidates without an endpoint (rejected: candidates are resolved relative to an existing service endpoint and fail fast otherwise).
