# Health probes

## HealthProbe SPI (#194)
- `core.health.HealthProbe` is the SPI for service health checks: `kind()`
  (`HealthProbeKind`: `http`, `tcp`, `ssh-banner`, `websocket`,
  `process-alive`, `script`), `capabilities()` descriptor
  (`HealthProbeCapabilities {targetType, timeout, description}`) and
  `probe(HealthTarget) -> ProbeResult {healthy, detail}`. Sealed
  `HealthTarget` variants are `UrlTarget {service, url}` (http/websocket),
  `HostPortTarget {service, host, port}` (tcp/ssh-banner),
  `ProcessTarget {service, processId}` and `ScriptTarget {service, command,
  expectedExitCode}`. All targets validate fields at the boundary.
- `HealthProbeRegistry` stores probes by kind (no duplicates), resolves
  `find`/`require`, lists by kind wire value and renders
  `ProbeCapabilityTable` markdown (`| Probe | Target | Timeout | Description |`).
- Built-in probes (2 s default timeout; network/IO failures become a failed
  `ProbeResult`, never an exception): `HttpStatusProbe` (GET, 200 only, no
  redirects), `TcpConnectProbe` (connect succeeds), `SshBannerProbe` (first
  line starts `SSH-`), `WebSocketUpgradeProbe` (ws/wss upgrade returns 101),
  `ProcessAliveProbe` (`/proc/<pid>` exists; Android/Termux are Linux) and
  `ScriptExitCodeProbe` (command exits with expected code before timeout,
  output discarded, killed on timeout).
- `HealthProbeStrategy {probes, mode}` is the per-service ordered strategy:
  JSON `{"probes":["http","tcp"],"mode":"first-success"}`; `mode` defaults
  to `first-success` and may be `all-must-pass`. `HealthProbeEvaluator`
  runs probes in order for one target: `first-success` stops at the first
  passing probe, `all-must-pass` requires every probe; unregistered probes
  and target-type mismatches fail with a reason; a throwing probe becomes a
  failed outcome. Result is `HealthEvaluation {health, outcomes, reason}`
  with `healthy`/`unhealthy` and `unhealthy: http (HTTP 503), ...` reasons.
  Decision 0068.
- Not wired into production yet: `RouterHandler`/`TunnelSupervisor` still use
  the separate `TunnelHealthProbe`/`HttpTunnelHealthProbe` port (#67,
  decisions 0068) rather than this registry/evaluator.
