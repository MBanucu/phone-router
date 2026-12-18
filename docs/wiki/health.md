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

## Production tunnel wiring (#254, decision 0095)
- `BuiltInHealthProbes` registers production built-ins: `registry()` (all
  six at 2 s, `HttpStatusProbe` 200-only), `registry(timeout)` (all six at
  one timeout) and `tunnelRegistry(timeout)` (all six at one timeout with
  `HttpStatusProbe.nonServerError(timeout)` accepting every status below 500
  plus `TcpConnectProbe`). `HttpStatusProbe.nonServerError(Duration)` is the
  tunnel reachability factory; the default `HttpStatusProbe` stays 200-only.
- `TunnelHealthStrategies` selects a `HealthProbeStrategy` per endpoint
  scheme: `http`/`https` -> `[http]`, `tcp` -> `[tcp]`, `first-success`;
  lookups are case-insensitive optional, blank/unknown schemes map to empty.
- `HealthProbeTunnelProbe` implements `TunnelHealthProbe` over the
  `HealthProbeRegistry` + `HealthProbeEvaluator`. `production()` uses a 5 s
  probe timeout, 5 attempts and a 2 s retry delay. Each address parses to a
  `UrlTarget` (http/https) or `HostPortTarget` (tcp host/port), then runs the
  scheme's strategy; malformed/unsupported addresses, missing ports,
  unregistered probes and target mismatches are unhealthy. Null/blank
  addresses throw; an interrupted retry restores the interrupt flag and
  returns false. `isHealthy(service, address)` uses the real service name
  (default one-argument form labels it `tunnel`).
- `TunnelSupervisor` default constructors and every default `RouterHandler`
  constructor install `HealthProbeTunnelProbe.production()`; `requireHealthy`
  passes the service name and `TunnelSupervisor.healthProbe()` exposes the
  installed probe. Injected `TunnelHealthProbe` constructors remain for
  tests. `HttpTunnelHealthProbe` remains tested for compatibility but has no
  production callers; HTTP (below 500 healthy) and TCP (`tcp://host:port`
  connect) behavior is identical to decisions 0068/0078.
- Tests: `BuiltInHealthProbesTest`, `HealthProbeTunnelProbeTest`,
  `HealthProbeWiringTest`; existing `HttpTunnelHealthProbeTest` and
  `TunnelSupervisorTest` stay green.
