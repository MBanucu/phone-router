---
title: Publish shortcut candidates into endpoint records (T4.1.2)
description: "CandidatePublisher offers are written to the current endpoint row with TTL through a generation-fenced update; withdrawal and expiry remove them and publish candidates.changed."
status: accepted
date: 2026-12-18
tags: [shortcut, candidates, endpoint, events, ttl]
type: decision
---

# Publish shortcut candidates into endpoint records (T4.1.2)

`core.shortcut.EndpointCandidatePublisher` bridges the in-memory `CandidatePublisher` (decision 0072) to the registry. `sync(service, port, now)` refreshes every registered source for `CandidateRequest{service, port}`, asks the publisher for the merged ranked candidates, and writes them into the current endpoint record. `withdraw(service, now)` withdraws all source offers for the service and removes this publisher's candidates from the endpoint. The publisher remembers the kind+address keys it last wrote, so candidates from other sources (agent registration from #78, `tunnel`, `proxy-fallback`) are preserved. `sweep(now)` removes every expired candidate (`expiresAt <= now`) from every endpoint record and returns the changed endpoints.

`SqliteEndpointDao.updateCandidates(service, generation, candidates)` updates only the `candidates` column under a `service` and `generation` fence and does not advance the generation, so lease heartbeats and registration fencing stay valid for an unchanged tunnel. The agent publisher's 2-argument overload delegates to the same fenced path, so every candidate change shares the event behavior. The update runs in one transaction, records one `candidates.changed` event in `event_log` only when the candidate list actually changes, and publishes that event after commit through the DAO's `EndpointEventPublisher` (shared `EventHub` in `RouterHandler`). `EndpointEvent` gains `CANDIDATES_CHANGED = "candidates.changed"`; the event keeps the endpoint generation, carries the full candidate list, and omits internals like other wire events. Replay remains generation-based, so a reconnect gets the current candidates in the subscribe snapshot instead of a same-generation replay.

Resolution already returns candidates from the endpoint record: an authorized `/_resolve/<service>` caller sees the published hotspot/LAN candidate, while an unauthorized caller still sees only tunnel/proxy-fallback candidates (decision 0035).

`scripts/verify-candidates.sh` (`CandidatesVerify` fixture plus `scripts/verify-candidates.py`) starts the router against a fake `NetworkAddresses`, shows `/_resolve/herdr` before the toggle, turns the hotspot interface on and receives `candidates.changed` with the hotspot candidate, shows resolve with the hotspot candidate (and checks unauthorized resolve hides it), turns the hotspot off and receives the withdrawal event, and shows resolve back to the tunnel candidate only.

Alternatives: advancing the generation through `flip` for a candidate change (rejected: it would invalidate the live agent's lease generation and heartbeat for an unchanged tunnel); storing every source's candidates separately on the endpoint (rejected: `CandidatePublisher` already merges sources with TTL, dedupe and ranking); replacing the whole candidate list (rejected: it would drop tunnel/fallback/agent candidates not owned by the shortcut publisher); emitting `endpoint.changed` with the same generation (rejected: clients fence endpoint changes by newer generation, and the change is not an endpoint flip); logging candidate events for generation replay (rejected: the subscribe snapshot already carries current candidates, and TTL refreshes would inflate the replay log).
