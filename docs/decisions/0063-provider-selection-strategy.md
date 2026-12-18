---
title: Provider selection strategy per service (T3.2.0)
description: "A service declares an ordered provider preference list plus constraints or auto; the phone filters by capabilities, health and quota, picks the first viable provider, keeps the viable order for failover, and logs the decision with its reason."
status: accepted
date: 2026-12-18
tags: [tunnel, provider, selection, audit]
type: decision
---

# Provider selection strategy per service (T3.2.0)

`core.tunnel.ProviderStrategy` is the service declaration: an ordered list of concrete `TunnelProvider` preferences (never `AUTO`, no duplicates) plus `ProviderConstraints {protocol, requiredLifetime?, noInterstitial}`. An empty preference list means auto: the phone considers every registered provider. JSON is `{"prefer":[...],"constraints":{"protocol":"http","requiredLifetimeSeconds":1800,"noInterstitial":true}}`; `prefer` may be omitted for auto, `requiredLifetimeSeconds` and `noInterstitial` are optional.

`core.tunnel.ProviderSelector` arbitrates selection. Candidates are the preferences in order, or for auto the registered providers in registry order (by wire id). A candidate is rejected when it is not registered, its capabilities do not match (protocol unsupported, fixed lifetime shorter than `requiredLifetime`, or browser interstitial when `noInterstitial` is set), its health is `unhealthy`, or `ProviderQuota.available(provider)` is false. A provider with no fixed lifetime satisfies any lifetime need; `unknown` health stays viable so a fresh provider can be selected. The selector returns `ProviderSelection {viableProviders, reason}`: the viable providers in failover order with the chosen one first, so failover (#69) walks the same list.

Every selection, including "no viable provider", is recorded in the audit log as action `select-provider` with actor `phone`, generation 0 and the reason string (`selected <id>; skipped <id> (<why>), ...` or `no viable provider; skipped ...`). `AuditEntry` gains an optional `reason` field (omitted from JSON when empty); the `audit_log` table gains `reason TEXT NOT NULL DEFAULT ''` (schema version 6, additive `ALTER TABLE` on upgrade).

Alternatives: hardcoding provider order per runner (rejected: the strategy belongs to the service); treating `unknown` health as unusable (rejected: a provider with no observation yet could never be chosen); a separate selection log table (rejected: the audit log is the single decision log).
