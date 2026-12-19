# Tunnels

Hardening decisions for provider wiring, protocol variants, rotation safety and process
lifecycle: [0109](../decisions/0109-tunnel-runtime-hardening.md).

## Provider plugin SPI (T3.1.0)
- `core.tunnel.TunnelProviderPlugin` is the one SPI every provider implements:
  `id` (concrete `TunnelProvider`, never `auto`), `capabilities`,
  `start(localPort) -> TunnelEndpoint {provider, address, expiresAt?}`,
  `health`, `stop`. Services select a provider by id and transport protocol
  through `TunnelProviderRegistry`; they never name a runner class.
- The registry is keyed by `(provider id, protocol)`: a provider with fixed
  per-instance protocol (Pinggy HTTP/TCP, Tailscale serve HTTP/TCP) registers
  one factory per protocol variant and each instance's `capabilities()`
  reports only that protocol. `find(id, protocol)` / `create(id, protocol)`
  pick the matching variant. `providers()` lists one prototype per provider
  id, `protocolVariants()` lists every variant, and selector health reads the
  most recently created plugin instance for that variant so live process
  health is not hidden by an idle prototype. `ProviderQuota` remains a
  selector port (production currently supplies all-available until provider
  quota tracking exists). The admin quota meter (#102, decision 0097) shows
  active endpoint counts per provider plus `TunnelCapabilities.lifetime` and
  `quotaNotes`; numeric limit/remaining is honestly `unknown` because no
  machine-readable quota data exists yet.
- `TunnelCapabilities` describes transport protocols (http/tcp/udp), address
  shape (public-url or host-port), optional lifetime, expiry-known,
  interstitial, auth modes (none/ssh-key/account-token), runner requirement
  (embedded, binary name or ssh) and quota notes. `expiryKnown` needs a
  lifetime; protocols and auth modes must be non-empty.
- The registry rejects duplicate or `auto` ids, orders providers by id and
  renders a markdown capability table from the descriptors (`CapabilityTable`).
  Runners #60-#63 implement the SPI; decision 0060.

## Cloudflared runner (T3.1.2)
- `core.tunnel.CloudflaredRunner` implements the SPI for `cloudflare-quick`
  on top of `ProcessRunner` (#59): runs `cloudflared tunnel
  --no-autoupdate --url http://127.0.0.1:<port>` with no restarts (failover
  is #69), waits up to 30 s for the endpoint, maps process state to health
  (`healthy` running, `unhealthy` failed/missing, `unknown` starting or
  stopped), and stops idempotently so a later start works. Capabilities:
  HTTP, `public-url`, no fixed lifetime, no interstitial, auth none, binary
  `cloudflared`.
- `TryCloudflareEndpointParser` (`EndpointParser`) accepts only a
  single-label `https://<name>.trycloudflare.com` at token boundaries;
  lookalike hosts, suffixes, ports and embedded query URLs are rejected.
- `ProcessState.BINARY_MISSING` throws `TunnelBinaryMissingException` with
  the binary and install hint (Termux `pkg install cloudflared` + official
  downloads URL); timeout or early exit throws `TunnelStartupException` with
  the reason and the last output lines. Decision 0065.
- `scripts/verify-cloudflared.sh` runs the live dummy-service check (or
  prints the binary-missing install path and exits 77 as a skip when
  cloudflared is absent); it resolves the fresh wildcard name through
  Cloudflare DoH because the phone's local resolver can lag behind the new
  DNS record. Live verifiers are excluded from the deterministic CI job.

## Provider selection (T3.2.0)
- A service declares `ProviderStrategy`: ordered concrete `preferences`
  (never `auto`, no duplicates) plus `ProviderConstraints` (protocol,
  optional required lifetime, no-interstitial for browsers), or auto (empty
  list). JSON `{prefer:[...], constraints:{protocol,
  requiredLifetimeSeconds?, noInterstitial?}}`.
- `ProviderSelector` walks preferences in order (auto: registered provider
  ids in wire-id order) and skips unregistered providers, providers without a
  variant for the constraint protocol, capability mismatches (fixed lifetime
  shorter than required, browser interstitial when forbidden), `unhealthy`
  health and exhausted quota. No fixed lifetime satisfies any lifetime need;
  `unknown` health is viable. It picks the first viable provider and returns
  the ordered viable list for failover (#69).
- Each decision is logged to the audit log as `select-provider` (actor
  `phone`, generation 0) with a reason naming the pick and skipped
  providers; decision 0063.

## Supervised mode (T3.2.5)
- `CommandType.SUPERVISE` (`supervise`) extends the /_agent command JSON with
  an ordered `providers` list (concrete ids, non-empty, unique) plus the
  existing `deadline`; `rotate-now`/`teardown`/`revoke` carry no providers and
  keep their wire shape. The phone resolves the viable order through
  `ProviderSelector` (`SupervisedMode.order`, audited `select-provider`) and
  sends it with `AgentCommandChannel.supervise`; no viable provider fails
  before sending.
- The owner ACKs when it accepts the order; an ignored order or an offline
  agent escalates at the deadline by withdrawing the service endpoint, reusing
  T2.3.1. The stub `SupervisedExecutor.execute(command, launcher)` walks the
  provider order, checks the injected clock against the deadline before each
  launch, fails over on a launch exception, returns the started provider, and
  throws `SupervisedOrderException` when the deadline passes or every provider
  fails. The Epic 5 Go agent implements the same wire contract (`supervise`
  in `agent/client`, #91, decision 0115). Decision 0107; verify with
  `scripts/verify-supervised-mode.sh`.

## Provider lifetimes and rotation timing (T3.2.1)
- `core.tunnel.ProviderLifetimeTable` holds the fixed free-tier lifetimes: Pinggy 60 min
  (HTTP/TCP), Serveo 10 min; Cloudflare Quick, localhost.run, bore, zrok,
  Tailscale Funnel and ngrok-direct publish no fixed lifetime (empty table entry).
- Acquire a replacement after `max(T - 5 min, 85% of T)` since issue
  (`acquireAfter(provider)` / `acquireAfter(Duration)` / `acquireAt(issuedAt,
  Duration)`); 85% is the midpoint of the 80-90% range, leaving 15% capped at
  5 min for health check, flip and ACK handover. 60 min -> 55 min,
  10 min -> 8 min 30 s, 2 min -> 1 min 42 s. Decision 0012 accepted;
  `ProviderLifetimeTableTest` also asserts the table matches the implemented
  runners' capability lifetimes.

## Through-tunnel health check (T3.2.2)
- `core.tunnel.TunnelHealthProbe` (`isHealthy(address)`) is the pre-flip gate.
  `HttpTunnelHealthProbe` sends GET to http(s) addresses with 5 s timeout,
  5 attempts and 2 s retry delay; status < 500 is healthy (4xx still proves
  the tunnel reaches the service), while 5xx, errors, timeouts and malformed
  addresses are unhealthy. For `tcp://host:port` endpoints it opens a TCP
  connection with the same timeout/retry loop; a refused, malformed or
  port-less tcp address is unhealthy. Decision 0068, extended in 0109.
  `RegistryValidation` accepts `tcp://host:port` endpoint/fallback/candidate
  addresses alongside http(s) URLs and host:port.
- `TunnelSupervisor.start` probes the plugin's endpoint before `flip`; an
  unhealthy endpoint stops the plugin, raises `TunnelUnhealthyException`
  naming service and address, and leaves any existing primary untouched. A
  successful check stores `HEALTHY` in the endpoint. Production health
  checks run through the `HealthProbe` SPI (`HealthProbeTunnelProbe` with
  `BuiltInHealthProbes.tunnelRegistry`, `TunnelHealthStrategies` per endpoint
  scheme: http/https -> `http` (<500 healthy), tcp -> `tcp` connect, 5 s
  timeout, 5 attempts, 2 s retry); `RouterHandler` production defaults to
  `HealthProbeTunnelProbe.production()`, accepts an injected
  `TunnelHealthProbe` for tests, and `TunnelSupervisor.healthProbe()` exposes
  the installed probe. The legacy `HttpTunnelHealthProbe` remains tested but
  is no longer used by production. Decision 0118; `ProviderSelector` health
  filtering stays separate.

## Rotation loop (T3.2.3)
- `core.tunnel.TunnelRotationLoop` rotates supervised tunnels when their
  acquire deadline arrives: `tick(now)` sweeps handovers and rotates due
  services, `rotateDue(now)` returns the rotated service names, and
  `rotate(service, now)` forces one rotation. The due instant is
  `ProviderLifetimeTable.acquireAt(issuedAt, lifetime)` using the lifetime
  the tunnel reported (`TunnelEndpoint.expiresAt`, e.g. Pinggy 60 min /
  Serveo 10 min); providers with no fixed lifetime (Cloudflare Quick,
  localhost.run, ...) never schedule an automatic rotation. Decision 0070.
- `TunnelProviderRegistry.registerFactory` supplies a fresh plugin for every
  tunnel lifecycle (`create(id)`); `register(plugin)` remains for singletons.
  This lets `TunnelSupervisor.acquireReplacement` start and through-tunnel
  health-check a replacement while the old tunnel keeps serving. The
  replacement becomes primary only through `HandoverCoordinator.start`
  (flip with old endpoint as `fallback`, `endpoint.changed` with reason
  `rotation`, `ackRequired`/`ackDeadline`/`handoverId`). The ACK deadline is
  `max(now + 1, oldExpiresAt - 1 min)` (T-1 min, clamped for short forced
  lifetimes), drain grace 5 s, handover mode from the matching route else
  `ack-barrier`.
- The old plugin stays tracked as retiring until the handover retires
  (subscriber ACKs + drain grace, or deadline), then a retirement listener
  stops it and the fallback clears with `endpoint.retired`. `stop`/`stopAll`
  stop running and retiring plugins and withdraw the endpoint; a failed
  acquire or handover stops the replacement and leaves the old primary
  untouched. `rotate` commits track-retiring, handover flip and promote under
  the supervisor monitor only, after starting/probing the replacement
  outside it; the retiring plugin/generation identity is fenced against a
  concurrent stop/failover, and any failure stops the acquired plugin.
- One service's rotation failure is caught per service, recorded with
  exponential backoff (5 s initial, doubling, 5 min cap) so the 1 s tick does
  not retry-storm it, and does not block other due services; a successful
  rotation clears its backoff. `tick` also renews running tunnels' fabricated
  24 h lease/expiry near half-life (12 h remaining) through
  `SqliteEndpointDao.renewSupervisedLease` while the plugin is healthy and
  the generation still matches; fixed-lifetime provider expiry is not
  extended. `RouterHandler` owns the loop and exposes `rotation()`;
  `RouterService` ticks it every second. `scripts/verify-rotation.sh` forces
  a 5-second lifetime (acquire ~4.25s) against a real server loop and
  asserts zero failed resolves/fetches through acquire -> dual-serve ->
  flip -> handover -> retire (decision 0129).

## Failover on spawn failure and early death (T3.2.4)
- `TunnelSupervisor.start` walks the ordered viable providers with fresh
  `registry.create` plugins: a spawn failure or unhealthy endpoint stops
  that plugin and tries the next viable provider with the same local port.
  One failed provider rethrows its original error; several failures throw an
  `IllegalStateException` naming each attempt. The running `ActiveTunnel`
  keeps the service config, endpoint, issuedAt and lifetime for rotation.
- `ProviderSelector.select(..., excluded)` skips an excluded provider as
  `(failed)`. `TunnelSupervisor.failover(service)` excludes the dead
  provider, stops the service's running and retiring plugins, tries the next
  viable provider and flips a new endpoint under the same stable service
  name with generation +1. No viable provider or a failed replacement
  withdraws the endpoint and throws. Failover skips the ACK barrier because
  the dead tunnel cannot keep serving.
- `failoverUnhealthy()` snapshots running plugins reporting `UNHEALTHY`,
  fails each over independently outside the supervisor monitor, and rethrows
  the first failure after processing all. `startMonitoring(Duration)` runs a
  daemon monitor (1 s in `RouterService`, stopped on shutdown) that calls this
  sweep; `stopMonitoring()` stops it. The supervisor monitor guards only short
  map/registration transitions and endpoint flips; plugin start, startup
  wait, health probe and stop run outside it, so a slow/bad service does not
  block operations for others.
  `scripts/verify-failover.sh` kills a scripted tunnel process and checks
  `/_resolve/<service>` returns the next provider's endpoint with the same
  service name. Decision 0073.

## Network-change reconnect (#104)
- `core.tunnel.NetworkChangeReconnect` is tick-driven over a `NetworkInterfaces` port (production
  uses the #76 `InterfaceEnumerator`). The signature is the ordered interface kind/name/address
  set; the first successful enumeration is the baseline, a different set must stay stable for the
  debounce window (default 2 s) before triggering once, and reverting or churning during the window
  cancels the pending change. Enumeration errors are logged and leave the baseline untouched.
  Failed reconnect actions retry with `ReconnectBackoff` (1 s doubling to 30 s cap, 0.5 jitter
  into `[base*(1-jitter), base]`, matching the Go agent cadence) using injected clock/jitter in
  tests; ticks with no due retry do nothing and `close()` ignores later ticks. Decision 0122.
- `TunnelSupervisor.reprobeAndRestartUnhealthy()` re-probes running managed tunnels through the
  installed `TunnelHealthProbe` (and plugin `UNHEALTHY` state) outside the monitor, restarts only
  unhealthy ones through normal provider selection (re-registering the endpoint with the next
  generation), leaves healthy tunnels untouched, and remembers failed restart configs in
  `pendingNetworkRestarts` for the next backoff retry; `stop`/`stopAll` clear them and
  `shortcutMode`-disallowed services are not retried.
- `RouterHandler.networkReconnect(...)` runs supervisor re-probe/restart then
  `AgentService.requestControlPlaneReconnect()`: `AgentCommandChannel.disconnectAll()` removes each
  live agent link and invokes its close callback (`AgentEndpoint` closes the WebSocket), so Go
  agents reconnect with their 1 s→30 s backoff+jitter and re-register current live endpoints; a
  close failure for one gadget is logged and does not block others. `RouterService` creates the
  loop, ticks it from the existing 1 s rotation thread after the LAN/mDNS loops, catches per-tick
  runtime failures and closes it on shutdown. Tests: `ReconnectBackoffTest`,
  `NetworkChangeReconnectTest`, `NetworkReconnectSupervisorTest`, `AgentReconnectTest`,
  `NetworkChangeWiringTest`, `NetworkChangeServiceWiringTest`. Decision 0122.

## Phone-managed services and supervisor (T3.1.6)
- `core.tunnel.ManagedService` is the JSON config `{service, localPort,
  strategy}` (port 1-65535, non-blank service without `/`, non-null
  `ProviderStrategy`); `SqliteManagedServiceDao` stores it in the
  `managed_services` table (`RegistryDatabase` v7, additive `IF NOT EXISTS`).
- `/_admin/services` is CRUD over that table (collection `GET`/`POST`,
  item `GET`/`PUT`/`DELETE`; 201/200/204/400/404/405/409). `POST` starts the
  tunnel and returns 502 with the config rolled back on failure; `PUT`
  restarts on change and restores the old config (endpoint withdrawn) on a
  502; `DELETE` removes the config then stops the tunnel and withdraws the
  endpoint.
- `TunnelSupervisor` owns one running plugin per service: select provider,
  `registry.create(id, protocol)` then `plugin.start(localPort)`, register an
  `Endpoint` with gadget `phone`, owner `supervised`, generation +1,
  `expiresAt`/`leaseExpiresAt` from the plugin or a renewable 24 h fallback
  for fixed-lifetime-less providers, health from the plugin, empty
  fallback/candidates. Start failures stop the plugin and leave no endpoint.
  `restart` stops the old plugin first, keeps the row to advance the
  generation, and withdraws on failure; `stop`/`stopAll` stop plugins and
  withdraw endpoints. `RouterHandler` wires the API and exposes `tunnels()`;
  `BuiltInTunnelProviders.registry(knownHostsFile)` registers every runner in
  production (cloudflared, Pinggy HTTP+TCP, localhost.run, Serveo, Tailscale
  serve HTTP+TCP, zrok), and `RouterService` builds it with the app-private
  `files/ssh/known_hosts` path and calls `stopAll()` on shutdown. Decision
  0067, hardened in 0078; verify with `scripts/verify-supervisor.sh`.

## Process runner (T3.1.1)
- `core.tunnel.ProcessRunner` supervises one external tunnel binary for the
  provider runners #60-#63. `ProcessRunnerConfig` carries the `command`,
  `maxRestarts` and `restartDelay`; an `EndpointParser` extracts the public
  endpoint address from one output line.
- `start()` spawns the command with merged stdout/stderr, reads output on a
  daemon reader thread while the supervisor waits on direct process exit
  (not stdout EOF), keeps the last 200 output lines in `output()`, and sets
  `endpoint()` plus state `RUNNING` on the first parsed address. A parser
  exception on one line is ignored and cannot kill supervision. `ProcessState`
  is `STARTING`, `RUNNING`, `BINARY_MISSING`, `FAILED` or `STOPPED`; a missing
  binary is a state, not an exception. Unexpected exit clears the endpoint
  and restarts after the delay up to `maxRestarts` times, then goes `FAILED`
  with endpoint cleared. Death is detected even when a descendant holds the
  output pipe wedged (reader join timeout then stream close). `stop()` kills
  the process and its descendants forcibly and is safe at any time;
  `awaitReady(timeout)` waits for the state to leave `STARTING`.
- Tests in `ProcessRunnerTest` use fake `sh` scripts for spawn, endpoint
  parsing (stdout and stderr), kill, restart-on-death, restart cap,
  bounded output and binary-missing state; decision 0104.

## Pinggy runner (T3.1.4)
- **Local-proxy requirement:** Pinggy HTTPS tunnel edges close the connection
  when a plain HTTP request carries a foreign directory `Host` (for example
  `demo.dir`). Services reached through `local-proxy` on Pinggy HTTPS leases
  must set `"upstreamHostMode": "endpoint"` in their service config; the
  default `"preserve"` keeps the client `Host` for virtual-host origins.
- `core.tunnel.PinggyRunner` implements the SPI for `pinggy` in HTTP and TCP
  modes (`PinggyRunner.http` / `.tcp`) as a subclass of shared
  `SshTunnelRunner` (synchronized start/health/stop, no duplicated lifecycle):
  ssh `-p 443 -T` with `BatchMode=yes` (keys only) forwards
  `-R0:localhost:<port>` to `free.pinggy.io` (HTTP) or `tcp@free.pinggy.io`
  (TCP). Its capabilities report only the instance protocol. `maxRestarts` is
  0: a dead ssh turns `health` unhealthy so failover can rotate instead of
  hiding a changed URL.
- `PinggyOutputParser` is the line parser: public hosts under Pinggy domains
  (pinggy.io/link/net/pinggy-free.link/online) pass, service hosts such as
  `free.pinggy.io` are rejected; HTTP URLs normalize to `https://<host>`,
  TCP URLs keep `tcp://<host>:<port>`. Ports longer than 5 digits or out of
  1-65535 are ignored (no `NumberFormatException` escaping into supervision),
  and parsing continues with later lines.
- Endpoints expire 60 minutes after start. Startup waits up to 30s; a missing
  ssh binary, timeout or early exit fails fast with the captured output and
  stops the process. Health is healthy while `RUNNING`, unhealthy once the
  process exits, unknown before start and after stop. Decision 0105;
  deduplicated in 0078.

## localhost.run and Serveo runners (T3.1.5)
- `core.tunnel.LocalhostRunRunner` implements the SPI for `localhost-run`
  on shared `SshTunnelRunner`: `ssh -T -o BatchMode=yes
  -R80:localhost:<port> nokey@localhost.run` on default port 22 (port 443
  closed in live check 2026-12-18). Anonymous HTTP tunnel; rotating
  `*.lhr.life` domain, no fixed lifetime (no expiry), no interstitial, auth
  `ssh-key`, runner `ssh`.
- `core.tunnel.ServeoRunner` implements `serveo` with `ssh -p 443 -T
  -R80:localhost:<port> serveo.net`. `BatchMode=yes` is omitted because
  Serveo's anonymous login uses zero-prompt keyboard-interactive, which
  BatchMode disables. Anonymous HTTP tunnel, 10-minute expiry, browser
  warning page, auth `ssh-key`, runner `ssh`.
- All SSH runners share `SshTunnelRunner`, which adds
  `-o ExitOnForwardFailure=yes`, `-o StrictHostKeyChecking=accept-new`,
  `-o UserKnownHostsFile=<app-private known_hosts>`,
  `-o GlobalKnownHostsFile=/dev/null` and `-o ServerAliveInterval=30` so the
  host key is pinned only in the app-private file and a failed remote forward
  does not leave an endpointless SSH session. It owns the 30 s startup wait,
  no restarts, missing ssh `TunnelBinaryMissingException` with the Termux
  `pkg install openssh` hint, timeout/early exit `TunnelStartupException` with
  captured output, health from process state and idempotent stop.
- `LocalhostRunOutputParser` accepts `lhr.life`/`localhost.run` subdomains
  and rejects service hosts (`admin.`, `docs.`, `www.`, apex);
  `ServeoOutputParser` accepts `serveo.net`/`serveousercontent.com`
  subdomains and rejects apex/`www.`/`console.`/`status.`. Both share
  `HostUrlEndpointParser`: token-boundary URL match, HTTPS normalization,
  lookalike and embedded-query rejection.
- `scripts/verify-ssh-runners.sh` runs the live dummy-service check for
  both runners (or prints the ssh-missing install path and exits 77 when ssh
  is absent). Decision 0066.

## Tailscale serve runner (T3.1.3)
- `core.tunnel.TailscaleServeRunner` implements the SPI for `tailscale-serve`
  on top of `ProcessRunner` through `ProcessTunnelRunner`: runs `tailscale
  serve --http=<port> http://127.0.0.1:<port>` or `--tcp=<port>
  tcp://localhost:<port>` (optional `--socket=<path>` before `serve` for the
  Termux userspace/proot tailscaled socket) with no restarts, waits up to 30 s
  for a tailnet `*.ts.net` endpoint, maps process state to health, and stops
  idempotently. Capabilities report the instance protocol (`http` or `tcp`),
  `public-url` shape (tailnet-only host), no fixed lifetime, no interstitial,
  auth `account-token`, binary `tailscale`.
- `TailscaleServeEndpointParser` accepts only HTTP/TCP URLs on a
  `<node>.<tailnet>.ts.net` host at token boundaries and rejects lookalikes,
  embedded query URLs and invalid ports.
- Missing binary, timeout or early exit fails fast with output tail and install
  hint; `BINARY_MISSING` raises `TunnelBinaryMissingException`.
  `scripts/verify-tailscale-serve.sh` runs the live dummy-service check against
  the userspace/proot tailscaled socket (or prints the missing-binary path and
  exits 77). Decision 0069.

## zrok runner + evaluation (T3.1.3)
- `core.tunnel.ZrokRunner` implements the SPI for `zrok` on top of
  `ProcessRunner` through `ProcessTunnelRunner`: runs `zrok2 share public
  --headless http://127.0.0.1:<port>` with no restarts, waits up to 30 s for
  `https://<token>.share.zrok.io`, maps process state to health, and stops
  idempotently.
- `ZrokEndpointParser` accepts only `https://<token>.share.zrok.io` at token
  boundaries and rejects lookalikes, embedded query URLs, ports and multi-label
  hosts. Capabilities: HTTP, `public-url`, no fixed lifetime, interstitial
  possible (free tier), auth `account-token`, binary `zrok2`.
- Evaluation (2026-12-18, this phone): official zrok v2 docs name the binary
  `zrok2` and say zrok is not supported on mobile devices; `zrok2` is absent
  here. `scripts/verify-zrok.sh` records the Linux/proot install and enable
  path (`zrok_*_linux_arm64.tar.gz`, extract `zrok2`, `zrok2 enable
  <account-token>`) and exits 77 as a skip when the live share check cannot
  run; the runner is verified by fake-process tests and the binary-missing
  path. Decision 0069.

## Go agent tunnel spawn (#90)
- `agent/tunnel` spawns one tunnel per configured service after manifest
  admission using argv templates (no shell interpolation) mirroring the Java
  runners: Cloudflare Quick primary, hardened SSH Pinggy HTTP/localhost.run/
  Serveo, Pinggy TCP (`protocol: tcp` -> `tcp@free.pinggy.io`), tailscale
  serve and zrok2. Unsupported providers fail closed at client construction;
  ports must be 1-65535.
- Endpoint parsing mirrors the Java domain/host/port/token-boundary rules and
  the parsed address is checked against the server's `requireAddress` grammar.
  Before registering, the supervisor probes `GET http://127.0.0.1:<port>/`
  (status < 500 healthy, bounded retries) for HTTP services, or TCP-connects
  `127.0.0.1:<port>` for `protocol: tcp` services (decision 0149); an
  unhealthy upstream kills the process and retries instead of registering.
- Registration sends `{type:"register", service, provider, endpoint,
  expiresAt, candidates:[]}` on the admitted WSS session; `expiresAt` is the
  provider fixed lifetime (Pinggy 60 min, Serveo 10 min) or 24 h fallback.
  Live endpoints re-register with the new lease after transport reconnect.
- Each tunnel runs in its own process group; unexpected death clears the
  endpoint and restarts with 1 s→30 s exponential backoff+jitter. Shutdown,
  terminal protocol/auth failures and server `revoke`/`teardown` commands kill
  the process tree (`kill(-pgid, SIGKILL)`); revoke/teardown mark the service
  disabled and send `command.ack`. Decision 0087;
  `scripts/verify-agent-client.sh` checks resolve returns the fake tunnel
  endpoint and shutdown kills the tunnel process tree.
- Heartbeat/rotation/orders (#91, decision 0115): each admitted service
  heartbeats every leaseWindow/3 (`rotateBy-now` capped at 24 h, else
  `LeaseInterval` option, else 15 min; past/far `rotateBy` treated as clock
  skew fallback). Heartbeat frames are `{type:"heartbeat", service,
  generation, health}` (`healthy` with a registered endpoint, `unhealthy`
  otherwise); the Java server sends no heartbeat ACK, so write/transport
  failure or deadline-rotation failure triggers reconnect/re-admission and
  live-tunnel re-registration without respawning. `rotate-now` and `rotateBy`
  deadline create a replacement tunnel attempt; `supervise` walks the
  provider order, skipping failed/unsupported providers before the command
  deadline; the registered replacement is promoted, `command.ack` follows the
  register frame for commands, then the old process tree is stopped. Failed
  command rotations keep the old tunnel without ACK; failed deadline rotation
  reconnects. Rotations are per-service serialized, keep no locks during I/O,
  and use the client lifecycle context so promoted tunnels survive reconnect.
  Phone-unreachable behavior (#92, decision 0116): per-service rotation
  deadlines live on the client lifecycle seeded by the last admitted
  `rotateBy`/lease policy, so an outage does not stop deadline rotation; the
  replacement endpoint is queued as current and the old tunnel retired offline,
  offline endpoint changes queue without error, and reconnect re-admits
  manifests then registers only the current endpoint per service (no stale
  replay). Retry/health logs stay on the capped 1 s→30 s backoff cadence.

## ngrok control plane spike (T3.3.1)
- Spike 2026-12-18 on this phone: Maven Central `com.ngrok:ngrok-java` 1.2.1
  (Beta, published 2026-12-17) has a Java 11 target and no runtime deps in
  `ngrok-java`; `ngrok-java-native` (`linux-android-aarch_64`, 3.8 MB jar with
  11.3 MB `libngrok_java.so`, ELF AArch64 built for `aarch64-linux-android`,
  NEEDED `libdl`/`libm`/`libc`, plus an armv7 classifier) pulls
  `slf4j-api` 2.0.6. Loading `com.ngrok.NativeSession` on Termux OpenJDK
  21.0.13/aarch64 succeeded and reported `agent.version=1.2.1`; `Runtime.load`
  extracts the `.so` to `java.io.tmpdir` then `System.load`s it.
- No ngrok session was started and the dev domain was untouched. Live
  session/listener/forwarder/SSE behavior and APK packaging (native jar
  vendoring, ART `java.io.tmpdir`, zero-dependency stack) are unverified.
  Decision 0071: external ngrok agent in Termux (#73) is the current
  control-plane path; embedded ngrok-java 1.2.1 stays a viable candidate for a
  later live test with Michael's go-ahead, closing the open spike in 0011.

## External ngrok agent path (T3.3.2)
- `scripts/ngrok-agent.sh` runs the external ngrok agent in Termux to forward
  the configured public base URL to the local directory port:
  `ngrok http --url=<BASE_URL> --log=stdout http://127.0.0.1:<DIRECTORY_PORT>`.
- Config lives at `$HOME/.config/phone-router/ngrok-agent.conf` (template
  `config/ngrok-agent.conf.example`; override with `--config` or
  `NGROK_AGENT_CONFIG`): `BASE_URL` must be an `https://` origin with a public
  DNS host and no path/query/fragment/userinfo; `DIRECTORY_PORT` defaults to
  8787. Env overrides are `PHONE_ROUTER_BASE_URL` and
  `PHONE_ROUTER_DIRECTORY_PORT`. This is the base URL config from decision
  0010, so an own domain later only changes config. Unknown/duplicate keys,
  malformed lines and invalid URLs/ports fail fast.
- Modes: `--check` validates config and ngrok presence; `--dry-run` prints the
  exact command and never starts ngrok; `run` execs it. The ngrok authtoken
  stays in ngrok's own config or `NGROK_AUTHTOKEN`, never in repo/config/output.
- `scripts/verify-ngrok-agent.sh` uses a fake ngrok to verify config parsing,
  overrides, missing binary and run arguments without starting ngrok or moving
  the live dev domain. Decision 0072; a real live start/domain move still waits
  for Michael's Epic 7 go-ahead.

## ngrok account quota via MCP (#294, fixed #299)
- The Status ngrok meter reads real account usage/limits from
  `https://mcp.ngrok.com/mcp` with JSON-RPC over Streamable HTTP: initialize
  handshake (`2025-06-18`), `notifications/initialized`, then `tools/call` for
  `platform_get_usage` (current-UTC-month `start_time`/`end_time` + context)
  and `platform_get_limits` (scopes `ngrok:usage:read` + `ngrok:limits:read`).
  Calls send `Authorization: Bearer <scoped PAT>`,
  `Accept: application/json, text/event-stream`, negotiated
  `MCP-Protocol-Version`, returned `Mcp-Session-Id` and `Mcp-Method`/`Mcp-Name`
  headers; tokens are trimmed/normalized before use and header text is
  validated. JSON and SSE responses (CRLF/CR, comments, BOM, arrays) and the
  official YAML-style meter report (`- name:`/`used:`/`included:`) are parsed,
  with structuredContent/text tables still supported; server errors are
  bounded and token-redacted. The token is entered in Settings or pushed as
  `Android/data/dev.mbanucu.phonerouter/files/ngrok-token`
  (`adb push ngrok-token /sdcard/Android/data/dev.mbanucu.phonerouter/files/ngrok-token`),
  imported on app start/resume into app-private storage and deleted; it is
  never logged or audited and is redacted from exports. Sources implement the
  `QuotaSource` SPI (`OAuthQuotaSource`, `PatQuotaSource`, `LocalQuotaSource`)
  with Settings selection (`auto` = OAuth -> scoped PAT -> local counting) and
  no dashboard cookies. Last successful account fetch + source + timestamp is
  cached and labeled when offline; missing account/offline without same-month
  cache shows the labeled directory-counted local fallback plus a Status
  `Fetch error:` line and one `ngrok-quota-error` audit entry per new failure
  transition, cleared on success (RouterService logs the bounded token-free
  reason). Decisions 0133, 0135 and 0141.
- OAuth path (#297, decision 0141): `NgrokOAuthDiscovery` reads the MCP
  protected-resource metadata (`/.well-known/oauth-protected-resource/mcp`, or
  the `WWW-Authenticate` `resource_metadata` URL) and authorization-server
  metadata (`login.ngrok.com`, OAuth then OpenID fallback), validating
  resource, required scopes, https endpoints, issuer, code/authorization_code
  support, PKCE `S256` and public-client `none` auth. `NgrokOAuthClient` is a
  public PKCE client using Client ID Metadata Document
  `config/ngrok-oauth-client.json` served as `application/json` by jsDelivr
  (`client_id` equals its jsDelivr URL, loopback redirect
  `http://127.0.0.1:18787/oauth/callback`, no secret). Authorization uses a
  random state + 32-byte S256 verifier, `resource` indicator and browser
  redirect; `NgrokOAuthCallbackServer` listens on `127.0.0.1` only, bounded
  request size/time, exact path, one callback; state/duplicate/error
  validation happens before exchanging the code. If preferred port 18787 is
  occupied, `NgrokOAuthFlow` falls back to an OS-assigned loopback port on
  the same `/oauth/callback` path and `NgrokOAuthClient` carries that
  actual redirect URI through authorization, callback validation and token
  exchange (decision 0146; live ngrok accepts alternate loopback ports on the
  registered path). `NgrokOAuthFlow` stores
  tokens in app-private `NgrokOAuthTokenStore` and rejects credentials changed
  while pending. `OAuthQuotaSource` refreshes within 60 s of expiry or once
  after an MCP 401, rotates refresh tokens, clears on
  `invalid_grant`/`invalid_token`, and rejects credentials changed during
  refresh/fetch so revoke/clear cannot be overwritten. Settings exposes
  Connect ngrok OAuth and Revoke / clear OAuth in the Settings ngrok subpage
  with pending/connected/not-connected status and a persistent token-free
  `OAuth: failed - <reason>` state; `MainActivity` logs `ngrok OAuth` stages
  and failures without URLs/state/code/tokens (decision 0146);
  revoke calls an advertised
  revocation endpoint if present (ngrok advertises none) and always clears
  stored tokens + quota cache. No dashboard session cookies are sent. Tests
  `NgrokOAuthTest`, `NgrokOAuthServerTest`, `QuotaSourceTest`,
  `NgrokMcpClientTest`, `NgrokMcpServerTest`, `NgrokQuotaMonitorTest`,
  `NgrokTokenTest`, `NgrokQuotaViewModelTest`, `NgrokMcpWiringTest`.

## Control-plane transports (#197)
- `core.controlplane.ControlPlaneTransport` is the directory-reachability SPI
  (`kind`, `capabilities {reachability, stableAddress, requiresAccount,
  dnsPointerRequired, description}`, `status {health, detail}`,
  `rejection(ControlPlaneTransportRequest)`). It is passive: `status()` only
  reports health and never starts ngrok, cloudflared, tailscale or LAN binds.
- `ControlPlaneTransportKind` is `ngrok`, `cloudflare-quick`,
  `tailscale-serve`, `direct-lan`; `ControlPlaneTransportRegistry` lists the
  four built-ins sorted, rejects duplicates/missing capabilities and renders
  `ControlPlaneTransportCapabilityTable`.
- `BuiltInControlPlaneTransports.registry([directLanStatus])` wraps existing
  paths unchanged: external ngrok agent script #73 (unknown, never started by
  the app; public, stable, account), `CloudflaredRunner` health (public,
  ephemeral trycloudflare.com, no account, needs DNS TXT pointer),
  `TailscaleServeRunner.http()` health (tailnet, stable ts.net, account) and
  `LanDirectoryServer.bindingCount()` listeners (LAN only). Selection never
  invokes runner `start`; the dev domain is not moved.
- `ControlPlaneTransportStrategy` defaults to `ngrok -> cloudflare-quick ->
  tailscale-serve -> direct-lan` (JSON `{"transports":[...]}`);
  `ControlPlaneTransportSelector` picks the first viable transport, skipping
  unavailable/unregistered/unhealthy/capability-rejecting/throwing ones, with
  unknown health viable and no viable transport failing closed. Iteration
  evaluates the whole chain so the reason lists all skipped transports.
- `GET /_admin/control-plane` (directory-admin auth, GET only) reports the
  configured strategy, selected transport, reason and each transport's
  capabilities plus live health/detail; `RouterHandler` wires it and exposes
  `controlPlaneTransports()`/`controlPlaneStrategy()`, and `RouterService`
  supplies live direct-LAN listener status. Activation/failover remains staged
  for Epic 7 with Michael's go-ahead; default behavior is unchanged. Decision
  0089.

## Providers
- HTTP: Cloudflare Quick primary; Pinggy/localhost.run/Serveo/zrok failover
  (all wired through `BuiltInTunnelProviders`, #218/decision 0109).
- SSH: bore.pub DNS verified dead 2026-12-18 (REFUSED) — not usable; #61 was
  repurposed to the Tailscale serve runner and zrok evaluation. Pinggy TCP
  (60-min expiry) and Tailscale serve remain available runners, and
  `phone-router-agent ssh-proxy` (#97, decision 0090) proxies SSH over
  resolved direct TCP candidates with pinned host keys; keys only. The Go
  agent supports Pinggy TCP services via optional `protocol: "tcp"` (#109,
  decision 0149); live Termux `ssh-termux` (local port 8022) is configured
  with route `/ssh-termux` and verified through `ssh-proxy` and the Pinggy
  TCP endpoint with the pinned sshd host key. NixOS SSH is still open: bore is
  dead and a replacement provider path needs Michael's next go-ahead.
- One tunnel per service; rotation for expiry/failover only; respect free
  provider terms, no quota evasion. A provider may publish a QUIC data-plane
  candidate only when its capability explicitly includes UDP support; current
  built-in providers declare HTTP/TCP only and register no QUIC candidate
  (decision 0168, [quic-data-plane](quic-data-plane.md)).
- Ngrok dev domain = stable name + control plane only, base URL is config
  so an own domain can replace it. Embedded ngrok-java 1.2.1 loads on the
  phone JVM (spike #72, decision 0071) but live behavior is unverified;
  external ngrok agent in Termux forwarding to the directory port (#73,
  decision 0072) is the current control-plane path/fallback. Never move the
  domain or start ngrok without Michael's explicit go-ahead (Epic 7).
- Provider limits/interstitials were Dec 2026 research; re-check before
  changing provider choices. SSE flushing through ngrok unverified.

## Leak rotation and kill switch (#105, decision 0120)
- One-tap leak response rotates all active managed tunnels immediately via
  `TunnelRotationLoop.rotateAllOnLeak` (LEAK handover retires old endpoints
  without the ACK barrier) and sends `rotate-now` to every agent-owned
  endpoint through `AgentService.rotateAll`; each affected service is audited
  `rotate-all` and a critical `leak` alert (`leak-rotate-all`) fires for the
  directory.
- The persisted kill switch stops managed tunnels and agent teardown
  (`teardown` orders, endpoints withdrawn), stops directory listeners, and
  blocks boot or ordinary starts until explicit re-enable; see
  [architecture](architecture.md) and decision 0097.
