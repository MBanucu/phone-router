---
title: Wire HealthProbe SPI into tunnel health checks (#254)
description: "Production tunnel pre-flip health checks run through the HealthProbe registry and evaluator with per-endpoint-scheme strategies while preserving HTTP below-500 and TCP connect semantics."
status: accepted
date: 2026-12-18
tags: [health, probe, spi, tunnel, supervisor, wiring]
type: decision
---

# Wire HealthProbe SPI into tunnel health checks (#254)

History: originally recorded as decision `0095` (duplicate number shared with [Token management UI create/revoke gadgets and directory token display/rotate (#101)](0095-token-management-ui.md)); renumbered to `0118` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`BuiltInHealthProbes` registers the built-in `HealthProbe` implementations in production:
`registry()` registers all six probes at the 2 s default timeout with the default 200-only
`HttpStatusProbe`; `registry(Duration timeout)` applies one timeout to every built-in; and
`tunnelRegistry(Duration timeout)` registers the built-ins with `HttpStatusProbe.nonServerError`
(any HTTP response below 500 is healthy) and `TcpConnectProbe`, preserving the pre-SPI through-tunnel
semantics from decisions 0068 and 0109. `HttpStatusProbe` keeps its 200-only default and adds the
`nonServerError(Duration)` factory so tunnel reachability does not weaken the general probe
contract.

`core.tunnel.TunnelHealthStrategies` selects a `HealthProbeStrategy` by endpoint scheme: `http`
and `https` map to `[http]` and `tcp` maps to `[tcp]`, each in `first-success` mode. Scheme keys are
lowercased; null/blank schemes and strategies are rejected; unknown schemes resolve empty.

`core.tunnel.HealthProbeTunnelProbe` implements `TunnelHealthProbe` through `HealthProbeRegistry`
and `HealthProbeEvaluator`. `production()` builds `tunnelRegistry(5 s)`, default strategies, a 2 s
retry delay and 5 attempts, matching the previous timeout/retry values. For each address it parses
the URI, selects the scheme strategy, builds a `UrlTarget` for http(s) or a `HostPortTarget` for
`tcp://host:port`, and evaluates the strategy; malformed addresses, unsupported schemes, missing
ports, unregistered probes and target mismatches are unhealthy (`false`). A null/blank address
throws `IllegalArgumentException`; an interrupted retry restores the interrupt flag and returns
`false`. `isHealthy(address)` delegates with a `tunnel` target service label while `TunnelSupervisor`
calls the default two-argument `isHealthy(service, address)` so probes receive the real service.

Wiring: `TunnelSupervisor`'s default constructor uses `HealthProbeTunnelProbe.production()`,
`requireHealthy` passes the service and address, and `TunnelSupervisor.healthProbe()` exposes the
installed probe. Every default `RouterHandler` constructor installs
`HealthProbeTunnelProbe.production()` instead of `HttpTunnelHealthProbe`; the production
`RouterService` path therefore uses the SPI with no configuration change. Constructors that accept
an injected `TunnelHealthProbe` remain for deterministic tests. `HttpTunnelHealthProbe` stays as a
tested compatibility implementation and is no longer referenced by production code.

Alternatives: changing the default `HttpStatusProbe` to accept every status below 500 (rejected:
the SPI built-in stays 200-only per decision 0106; tunnel reachability uses the explicit factory);
replacing the `TunnelHealthProbe` port with raw `HealthTarget` inputs in `TunnelSupervisor`
(rejected: unnecessary churn across existing tunnel tests and wiring); hardcoding HTTP/TCP
selection in the supervisor (rejected: scheme strategies live in `TunnelHealthStrategies`);
moving retries into `HealthProbe` implementations (rejected: probes evaluate one target and the
tunnel adapter owns the endpoint attempt loop). Tests: `BuiltInHealthProbesTest`,
`HealthProbeTunnelProbeTest`, `HealthProbeWiringTest`; existing `HttpTunnelHealthProbeTest`,
`TunnelSupervisorTest` and health SPI tests stay green.
