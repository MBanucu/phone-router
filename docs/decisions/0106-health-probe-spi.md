---
title: Health probe SPI, built-in probes and per-service strategy (#194)
description: "Health checks become pluggable probes behind one HealthProbe SPI with a capability descriptor, built-in http/tcp/ssh-banner/websocket/process-alive/script probes, a registry, and a per-service ordered strategy with first-success or all-must-pass evaluation."
status: accepted
date: 2026-12-18
tags: [health, probe, spi, registry, strategy]
type: decision
---

# Health probe SPI, built-in probes and per-service strategy (#194)

History: originally recorded as decision `0068` (duplicate number shared with [Through-tunnel health check before flip (T3.2.2)](0068-through-tunnel-health-check.md)); renumbered to `0106` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.health.HealthProbe` is the health-probe SPI: `kind()` returns a `HealthProbeKind` (`http`, `tcp`, `ssh-banner`, `websocket`, `process-alive`, `script`), `capabilities()` returns a `HealthProbeCapabilities {targetType, timeout, description}` descriptor, and `probe(HealthTarget)` returns a `ProbeResult {healthy, detail}`. Targets are typed records implementing sealed `HealthTarget`: `UrlTarget {service, url}` for HTTP/WebSocket, `HostPortTarget {service, host, port}` for TCP/SSH banner, `ProcessTarget {service, processId}` for process-alive and `ScriptTarget {service, command, expectedExitCode}` for the custom script probe. All targets validate their fields at the boundary (non-blank service without `/`, valid port, absolute URL with a host, positive process id, non-empty command).

`core.health.HealthProbeRegistry` stores probes by kind, rejects null/duplicate probes and missing capabilities, resolves `find`/`require`, lists probes ordered by kind wire value and renders a markdown table through `ProbeCapabilityTable` (`| Probe | Target | Timeout | Description |`).

The built-in probes use a 2 s default timeout and turn network or IO failures into a failed `ProbeResult` with a detail string, never an exception: `HttpStatusProbe` sends a GET (no redirects) and passes only on HTTP 200; `TcpConnectProbe` passes when a TCP connect succeeds; `SshBannerProbe` passes when the first line starts with `SSH-`; `WebSocketUpgradeProbe` sends an RFC 6455 upgrade request (`ws`/`wss`) and passes on HTTP 101; `ProcessAliveProbe` passes while `/proc/<pid>` exists (Android, Termux and CI are Linux); `ScriptExitCodeProbe` runs the command with output discarded and passes when it exits with the expected code within the timeout, killing the process on timeout.

`core.health.HealthProbeStrategy {probes, mode}` is the per-service ordered strategy: JSON `{"probes":["http","tcp"],"mode":"first-success"}`. Probes must be non-empty, concrete and unique; `mode` is `first-success` (default when omitted) or `all-must-pass`. `HealthProbeEvaluator` runs the strategy for one target: `first-success` stops at the first passing probe, `all-must-pass` requires every probe to pass. Unregistered probes and probes whose target type does not match the target fail with a reason, and a probe that throws becomes a failed outcome (`probe error: ...`) instead of crashing the check. The result is `HealthEvaluation {health, outcomes, reason}` where health is `healthy` or `unhealthy`, outcomes list each run probe with its detail, and reason is `healthy: <probe>`, `healthy: all passed (<probes>)` or `unhealthy: <probe> (<detail>), ...`.

Alternatives: keeping one hardcoded HTTP health check (rejected: TCP, SSH banner, WebSocket, process and script services false-flip); throwing from a probe on an unhealthy target (rejected: an unhealthy target is normal data for health checks, so failures are `ProbeResult.fail`); logging every health evaluation to the audit log (rejected for this issue: periodic health checks would flood the decision log; the audit entry belongs to the through-tunnel check before flip, #67); adding the strategy to `ManagedService` now (rejected for this issue: the SPI and strategy land first, the supervisor and config wiring follow with #67).
