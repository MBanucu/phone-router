---
title: Failover to next provider on spawn failure and early death (T3.2.4)
description: "TunnelSupervisor walks the viable provider order during start, fails a running tunnel over to the next viable provider when its plugin turns unhealthy, and flips the replacement under the same stable service name with the next generation."
status: accepted
date: 2026-12-18
tags: [tunnel, supervisor, failover, monitor]
type: decision
---

# Failover to next provider on spawn failure and early death (T3.2.4)

`TunnelSupervisor.start` walks the ordered `ProviderSelection.viableProviders()` through one shared `startViable` helper: each candidate gets a fresh plugin from `TunnelProviderRegistry.create`, is started, health-checked through `TunnelHealthProbe`, and flipped; a provider that throws on start or fails the health probe is stopped and the next viable provider is tried with the same local port. On success the running `ActiveTunnel` keeps the service config, plugin, endpoint, issued time and lifetime, so rotation timing stays consistent after a failover startup. When every provider fails, a single-provider failure rethrows the provider's original exception (keeping `TunnelBinaryMissingException` / `TunnelUnhealthyException` contracts), while multiple failures throw an `IllegalStateException` naming the service and each provider with its error.

`ProviderSelector.select(service, strategy, now, excluded)` adds an explicit excluded-provider set; an excluded provider is skipped with reason `(failed)` and the audit reason shows it. The existing three-argument `select` delegates with an empty set. `TunnelSupervisor.failover(service)` uses it: it selects with the failed provider excluded, stops the service's running and retiring plugins, starts the next viable provider through `startViable`, and flips a new endpoint under the same stable service name with the next generation (the directory route name does not change). If no provider is viable or every replacement fails, the endpoint is withdrawn and the error propagates. `failoverUnhealthy()` sweeps only running services whose plugin reports `EndpointHealth.UNHEALTHY`, returns the replaced endpoints, and rethrows the first failure after processing all unhealthy services. `startMonitoring(Duration)` runs a daemon monitor that calls `failoverUnhealthy()` periodically; `stopMonitoring()` stops it, and `RouterService` starts it with a 1 s interval after building the handler and stops it before `stopAll()` on shutdown alongside the rotation loop (#68). A monitor failover error is not fatal for other services: the dead endpoint is already withdrawn by `failover`, and the monitor keeps watching the remaining tunnels.

Rotation (#68, decision 0070) dual-serves a fresh tunnel through `HandoverCoordinator`, while failover skips the ACK barrier because the dead tunnel cannot keep serving: the new endpoint flips immediately with the next generation and the same stable service name.

`scripts/verify-failover.sh` (`FailoverLiveVerify`) runs two scripted `ProcessRunner` tunnel plugins behind the admin API, kills the primary tunnel process, and verifies `/_resolve/<service>` returns the next provider's endpoint with generation 2 under the same service name.

Alternatives: retrying the same provider before moving on (rejected: a dead tunnel or missing binary needs a different provider, and a new tunnel from the same provider can publish a different URL; “next provider” is the ordered viable list); withdrawing the old endpoint before starting the replacement (rejected: the dead row stays until a replacement flips, and is withdrawn only when no replacement can start); relying on `ProcessRunner` restarts (rejected by decision 0064: restarts can hide a changed URL; the supervisor owns cross-provider failover); a background thread inside each plugin instead of a supervisor monitor (rejected: plugin health is already part of the SPI and one supervisor sweep works for every provider).
