# Architecture

Phone app = DNS-style directory, not a data proxy. The ngrok dev domain is
control plane only (registry, auth, lookups, redirects, agent registration,
endpoint events). Each gadget spawns an ephemeral tunnel next to its service
and registers the current endpoint; clients resolve via the phone, then
connect directly to the ephemeral tunnel, bypassing ngrok quota.

Step-by-step use-case graphs (B-ngrok setup, publish, on-demand resolve/connect, lease switching, provider setup) live in [use-cases](use-cases.md) and [docs/use-cases](../use-cases/README.md) (decision 0150).

Directory network graph (#386, decision 0170): Android-free `core.graph`
models blocks (`device`, `gadget`, `service`, `route`, `lease`, `provider`,
`process`) and communication arrows (`agent`, `resolve`, `route`, `lease`,
`tunnel`, `upstream`, `publish`) with protocol, direction, state,
generation, health and optional quota; `NetworkGraphBuilder` assembles them
from directory facts and `GET /_admin/graph` serves the snapshot behind the
admin token guard. The app `Graph` destination hosts the Android canvas block
view and the connection-arrow diagram: `GraphCanvasViewModel`/
`GraphCanvasLayout` with `GraphCanvasView` draw kind-grouped blocks from the
shared state snapshot (#387, decision 0176), `GraphDiagramLayout`/
`GraphDiagramView` render blocks with `<protocol> · <state>` connection
arrows, directional arrowheads and state tones (#388, decision 0173), and
tapping a block or arrow opens a detail page (#389, decision 0174), fed by
`RouterService.directoryGraph()` / `RouterHandler.networkGraph()`. Event-
driven live updates (#390, decision 0175) use `core.graph.DirectoryGraphFeed`
refreshed by directory endpoint events and route mutations and forwarded to
the app through `RouterService.observeDirectoryGraph`, with the 1 s tick as
fallback. Design/accessibility (#391, decision 0178) is implemented; see
[graph](graph.md) and [ui-shell](ui-shell.md).

Resolver agent mode + local DNS server (#329, decision 0152): the Go agent
`resolver` mode binds a loopback-only UDP DNS server for a configured
`<service>.<suffix>` directory suffix, looks up the full directory name at
`/_resolve/<directory-name>` (decision 0162, #341), answers A/AAAA with a
configurable local answer IP (default `127.0.0.1`), caches lookups by
generation and lease expiry, forwards other names to an upstream UDP
resolver, and fails closed on expiry, 404/revocation, auth/malformed errors
and unreachable past expiry. See [resolver](resolver.md); the SNI/Host local
proxy (#330, decision 0151) is separate.

On-demand endpoint lease (#332, decision 0156): resolving a published name
with no unexpired stored endpoint sends `lease.request` over the owning
publisher's live `/_agent` socket (3 s bound), and the publisher's optional
`onDemand` service defers tunnel spawn until asked, reuses a running endpoint
or starts its supervisor, and answers `lease.response` with provider/endpoint/
generation/expiry; the directory validates, applies shortcut/privacy rules,
audits `resolve` and relays the lookup JSON without storing endpoint state.
Publisher failures or refusals answer `lease.error` and resolve 404 fail-closed.
The exact JSON frames and bounds are frozen in
[on-demand-lease-protocol.schema.json](../on-demand-lease-protocol.schema.json)
/ guide [on-demand-lease-protocol.md](../on-demand-lease-protocol.md)
(decision 0160, #337), enforced by Go and Java contract tests.

Directory-owned lease setup/control (#331, decision 0157): `core.lease` on
device B owns `LeaseState`/`LeaseStateMachine` (`started -> registered ->
published -> probing -> active -> draining -> retired`, terminal retirement
from any live state), `LeaseProviderCatalog` armed argv templates matching
the agents' allowlist, and `LeaseController` (provider selection, admission
arms `providers`/`templates`/`directoryRotation`, registration/heartbeat
state, one directory-controlled `supervise` rotation per due lease, ACK
drain/retire, expiry/revoke/handover/shutdown fail-closed). `AgentService`/
`AgentSession`/`RouterHandler`/`RouterService` wire it into the live control
plane; the Go agent executes armed templates/providers and leaves deadline
rotation to the directory when armed, while keeping the allowlist and
reporting health. TLS naming is decided in #339 (decision 0158): one
operator-owned domain `D` names directory `<service>.<D>` and registrar
`registrar.<D>` with split-horizon DNS and publicly trusted ACME DNS-01
`*.<D>` certificates; certificate provisioning and local-proxy termination
remain follow-up work. Epic 11 (#376, decision 0165) adds the `.dir`
local-CA trust path: the directory serves a signed public trust bundle at
`GET /_trust/bundle`, clients verify it against out-of-band bootstrap key
pins, and rotation/revocation use monotonic generations and a revoked-CA
fingerprint deny list; the private CA key is never distributed by the
directory. See [trust-bundle](trust-bundle.md). Browser trust verification is
implemented in #382 (decision 0171): `phone-router-agent trust verify` checks
a `.dir` HTTPS endpoint against the installed browser/system CA bundle and
verified trust state, while NixOS browsers read the system bundle paths wired
by the NixOS module. Resolver probe reporting/failure repeat is implemented
in #338 (decision 0159). Epic 14 (#405, decision 0168) designs QUIC as the
preferred data-plane transport: the publisher registers an additive
`quic://host[:port]` candidate in the same generation as the primary
TCP/HTTPS fallback endpoint, QUIC v1/TLS 1.3 streams carry PRQ1 PROBE/DATA
streams to the configured origin loopback port, and `auto` fallback to TCP is
allowed only before client bytes for transport failures, never for
TLS/trust/expiry/stale failures; implementation follows in #407-#413. See
[quic-data-plane](quic-data-plane.md). Phone SSH service name and trust
model are designed in #395 (decision 0177) and the client behavior and
configuration are implemented in #397 (decision 0181): the stable
`ssh.dir`/`ssh.<D>` name maps to the existing phone `sshd` on
`127.0.0.1:8022` while `ssh-termux` stays as rollback; the publisher
registers a TCP lease, `ssh-proxy` resolves fresh per connection, accepts
ranked direct TCP candidates plus a valid TCP endpoint, probes with a TCP
connect and optional SSH banner before piping raw bytes, and the
out-of-band pinned ed25519 host key under `HostKeyAlias phone-router-ssh`
with key-only service auth is the mandatory server identity; lease rotation
drains old SSH sessions on their TCP connection, failures fail closed and
`sshd` is never restarted or reconfigured (see [ssh](ssh.md) and use case 8
in [docs/use-cases](../use-cases/08-ssh-service/README.md)). Repackaging and stream migration is designed in #340
(decision 0161): same Android app and Go binary with additive config/schema,
per-service dual-run while legacy routes keep serving, new connections switch
to the directory name while existing HTTP/HTTPS/WebSocket/SSE streams drain on
their old lease/generation, raw TCP/SSH stays on the legacy/`ssh-proxy` path
until a TCP proxy exists, and the legacy route/token stays as rollback until
verified drain then retires; live cutover requires Michael's go-ahead and
never restarts sshd/herdr or moves ngrok (see use case 5 in
[docs/use-cases](../use-cases/05-repackaging-stream-migration/README.md)).

## Stack (decided from phone probe, 2026-12-18)
- App: plain Java 17, **zero external dependencies**, no Gradle, no Kotlin.
  Build via vendored termux-apkbuild, same `./build.sh` on phone and CI;
  install/launch via `./install.sh` (adb to the phone at 127.0.0.1:5555).
  `./build.sh` defaults to the release variant (`out/phone-router.apk`, not
  debuggable); `./build.sh debug` generates a manifest with
  `android:debuggable="true"` and builds `out/phone-router-debug.apk` for
  `adb run-as`. `./install.sh [release|debug]` installs the matching APK.
  `build.sh` keeps both variants on one persistent signing identity
  (`KEYSTORE` defaults to `$HOME/.android/debug.keystore`; apkbuild lazily
  creates it when absent and build.sh pins the existing path once present).
  Updating an existing install fails closed instead of risking data (#312,
  decision 0145):
  `install.sh` compares the installed APK's SHA-256 signer certificate via
  `apksigner` with the new APK and refuses a different signing key or a
  versionCode downgrade, warns on release <-> debug switches, stops the app
  and backs up app data first to `out/backups/<package>-<variant>-<UTC
  stamp>-<pid>.tar` via `adb exec-out run-as` when debuggable or `.ab` via
  `adb backup -f <file> -noapk <package>` (phone confirmation) for release and
  requires a valid non-empty backup; any backup failure/cancel aborts before
  install. It installs only with `adb install -r --no-incremental` (never
  uninstall/`pm clear`), then fails naming the backup if `firstInstallTime`
  changed (possible wipe) before starting `MainActivity` and checking
  `pidof`. Backups under git-ignored `out/` may contain secrets; fresh
  installs skip backup/signature/downgrade preflight.
  `scripts/verify-ci-gates.sh` `check_install_script` fake-driver tests cover
  these paths.
- Test runner speed (#303, decision 0139): `./test.sh` runs `*Test.java` mains
  in one Java process through `test/dev/mbanucu/phonerouter/TestRunner.java`
  (reflection `main` invocation) after `scripts/test_isolation_audit.py`
  rejects `System.exit`, shutdown hooks, process-wide property/default
  mutations and mutable static fields in tests fail-closed.
  `scripts/test_compile.py` keeps core/test classes in `out/test-cache/` keyed
  by source SHA-256 plus declared type names, compiles only changed files and
  referenced dependents, prints `compile: cached|incremental|full`, and falls
  back to a clean full compile on deletions or incremental javac failure.
  Local default is fast without coverage; `--fast` is explicit, `--only`
  selects classes/simple names/package areas/globs (repeated patterns union),
  `--affected` maps git diff against `origin/main` (fallback `main`), and
  `--parallel [N]` / `--jobs N` runs N single-JVM shards (1..64). Partial
  modes fail closed on zero matches/unmapped code and refuse `--coverage`.
  `--coverage` opt-in, `CI=true` default, the workflow `test` job and
  `scripts/verify-coverage.sh` run the full suite with the pinned JaCoCo
  0.8.16 agent, merge parallel shard exec files, write HTML/XML/CSV reports
  plus a Markdown summary under `out/coverage/`, and fail when line coverage is
  below 85% or branch coverage is below 70% (`scripts/coverage_gate.py`;
  constants ratchet up as coverage improves). The gate fails closed on an
  empty or header-only CSV, missing columns, non-integer/negative counts and
  zero metric totals instead of treating 0/0 as 100%. The summary carries
  totals, a per-package table with line/branch/method percent and a mermaid
  `xychart-beta` bar chart. CI writes the summary to the job step summary and
  uploads the `coverage-report` artifact, including when the gate fails;
  `scripts/ci_wiring_check.py` fails if CI or `verify-coverage.sh` drops
  `./test.sh --coverage`.
- Coverage trend (#192, hardened #221, all-point history #313): `scripts/coverage_history.py` appends
  `date,commit,line_percent,branch_percent` rows to `history.csv` on the
  orphan `coverage-history` branch and renders a mermaid `xychart-beta` line
  trend of every history point (optional explicit limit still accepted) with
  unique `date commit[:7]` x-axis labels and data-fitted y-axis bounds, plus
  an all-points history table (`Date | Commit | Line percent | Branch percent`)
  and delta vs the latest prior main row (the workflow passes
  `--current-commit "$GITHUB_SHA"` so main pushes never compare a row with
  itself). Append validates the new report, date/commit and existing rows
  before writing, dedupes by commit and replaces the file atomically through
  a temp file and `os.replace`, so invalid input never truncates history.
  CI's `test` job reads that branch for the summary (PRs show delta vs latest
  main); a separate `coverage-history` job with `contents: write` runs only
  on main pushes and appends the row. `scripts/verify-coverage-trend.sh`
  checks append, the all-point chart/table, unique x labels, delta and the
  workflow guards against a deterministic JaCoCo fixture without rerunning
  `./test.sh` (the real report and gate stay in `test` and
  `verify-coverage.sh`); decisions 0064/0144, timing 0129.
- Fail-closed gates and deterministic verifiers (#221): all workflow actions
  are pinned to 40-char commit SHAs and audited against the Node24 action
  table in `scripts/ci_wiring_check.py` (decision 0143). `scripts/architecture_check.py` rejects
  both `android.*` imports and fully-qualified `android.`/`androidx.`
  references in core/. `scripts/test_presence.py` requires a substantive
  (added non-comment line) `*Test.java` change in the package directory
  matching each changed `app/src` Java source; unrelated test packages,
  `*Verify.java` fixtures and deletion-only edits do not satisfy it.
  `scripts/wiki_log_index.py --check` fails when `docs/wiki/log/_index.md`
  is missing, stale, malformed or carries an invalid calendar date; CI
  generates the index before checking. `scripts/wiki_lint.py` fails closed on
  missing/empty/oversized or unlinked folder `CONTEXT.md` contracts, missing
  wiki/index/state/log files, unlinked topic pages, broken relative links,
  invalid state sections or Done claims still marked "in review", missing
  decision references, invalid or unindexed decision records and duplicate
  decision numbers;
  CI's wiki job runs it. `format.sh` rejects unknown arguments
  with exit 2 before downloading or rewriting; `test.sh` and `format.sh` retry
  jar downloads with curl. `scripts/verify-ci-gates.sh` exercises every gate
  with bad and good inputs. CI compiles core Java once in `verify-classes`
  (`scripts/verify-compile-core.sh`), uploads the `verify-classes` artifact and
  runs deterministic `verify-*.sh` scripts in parallel matrix shards (`local`,
  `coverage`, `coverage-trend`, `rotation`) that consume the prebuilt classes
  through `PHONE_ROUTER_CORE_CLASSES`; `scripts/verify-java.sh` validates the
  prebuilt directory fail-closed (or compiles locally when unset) and compiles
  only fixture sources, so each script no longer recompiles all core Java
  (decision 0125). Live-network / external-binary verifiers are excluded
  explicitly and exit 77 when their binary is absent.
  `scripts/ci_wiring_check.py` enforces action SHA pins and audited Node24
  action SHAs, exactly-once shard
  assignment, exclusion of every live script and explicit comment,
  compile/artifact/env wiring, no direct `javac` in verify scripts,
  explicit classification of every `*Verify.java` class, and no fixed
  numeric sleeps in verify scripts/fixtures (condition waits with named poll
  intervals instead; decision 0129); `merge_group` triggers, stable
  `verify (${{ matrix.shard }})` check names and docs-only skip/gate wiring
  for the required verify jobs are enforced for future merge queue
  availability (decision 0142); decision 0111.
- CI caching (#281, decision 0126): `build.yml` `test`/`verify` cache the pinned
  JaCoCo jars and `quality.yml` `format` caches google-java-format via pinned
  `actions/cache` under `~/.cache/phone-router`, keyed by runner OS, version and
  full SHA-256 with no `restore-keys` (scripts still fail closed on checksum
  mismatch). `setup-go` is pinned to v7.1.0 (`d8cbb804...`, Node24) after
  the Node20 v5.6.0 deprecation warning (#311, decision 0143); all other
  actions were audited to their latest Node24 releases and pinned SHAs
  (`actions/checkout` v7.0.1, `actions/setup-java` v6.3.0, `actions/cache`
  v6.1.0, `actions/upload-artifact` v7.0.2, `actions/download-artifact`
  v8.0.2, `dorny/paths-filter` v4.0.3), and `ci_wiring_check.py` rejects
  unknown actions or unaudited SHAs. `setup-go` enables its module/build cache (`cache: true`,
  `cache-dependency-path: agent/go.sum`) in both Go jobs. `setup-java` dependency caching is not applicable (no Maven/Gradle/SBT),
  and the Android SDK is not cached because the hosted image already ships
  android-35/build-tools 35.0.0. `scripts/ci_wiring_check.py` parses the
  `test.sh`/`format.sh` pins and fails on missing or stale cache keys or disabled
  Go cache; `scripts/verify-ci-gates.sh` covers bad fixtures.
- Foreground service type specialUse; HTTP/1.1 + WebSocket + SSE server
  written in-repo (`core/http` etc.). Android built-in org.json + SQLite.
  Core logic Android-free under core/ so JVM tests run without an emulator
  (CI architecture gate enforces: no `android.*` imports or fully-qualified
  references in core/).
- Gadget agent/helpers (Epic 5): Go single binary; pinned direct
dependencies `coder/websocket` for WSS and `quic-go` for the Epic 14 QUIC
data plane (decision 0168; #407). Skeleton (#88): `agent/` Go module (`go 1.23`) with a
  strict fail-closed JSON config (`directoryUrl`, `gadgetId`, optional
  `tokenFile`, non-empty unique `services` with `localPort`, concrete
  provider and optional `protocol` HTTP default/TCP Pinggy), token only from
  `PHONE_ROUTER_AGENT_TOKEN` or `tokenFile` (never
  argv/log), and `--print-config` printing `"token": "[REDACTED]"`; CI `agent`
  job runs gofmt/vet/test and linux amd64+arm64 cross-compiles with
  `CGO_ENABLED=0`. Publisher virtual registrar (#328, decision 0153):
  optional `registrar` config (`hostname`, loopback `dnsListen`/`apiListen`,
  `apiKeyFile` or `PHONE_ROUTER_REGISTRAR_API_KEY`) wires `agent/registrar`
  into the live CLI alongside the client. DNS UDP/TCP intercepts only the
  configured registrar hostname to `127.0.0.1` (AAAA NODATA, other names
  REFUSED, malformed FORMERR, not recursive) and `POST
  /api/register|renew|delete` with a bearer API key (failed guesses throttled,
  strict 4 KiB bodies, exact application/json media type, loopback
  `host:port` origins) maintains per-name
  generations and a one-year (31536000 s) lease default; expiry withdraws
  fail-closed, directory
  failures return 502 without local state. The API contract is
  [registrar-api.openapi.json](../registrar-api.openapi.json) with the guide
  [registrar-api.md](../registrar-api.md) (decision 0155);
  `TestRegistrarAPISchemaMatchesProduction` drives the live server and checks
  its responses against the schema. `agent/registrar.HTTPDeclarer`
  sends gadget-bearer `/_publish` declarations with a bounded redirect-free
  client; the directory stores `name -> origin:host` in SQLite
  `published_names` (`RegistryDatabase` v8, `PublishedName`/
  `SqlitePublishedNameDao`, ownership/generation fencing and tick expiry) via
  `core.publish.PublishEndpoint` wired in `RouterHandler` (no endpoint lease
  stored). Publisher self-registration (#396, decision 0179): optional
  per-service `publish: true` requires the `registrar` block and a normalized
  lowercase directory hostname with a dot; before `/_agent` admission the
  live agent calls the local registrar `POST /api/register` with the registrar
  `Host` header and API key, and the registrar declares `name ->
  127.0.0.1:<localPort>` through gadget-bearer `/_publish` with the one-year
  default TTL and generation fencing. Invalid publish config, foreign
  ownership, stale generations and declaration errors fail closed before the
  session starts. On-demand resolution (#332, decision 0156) wires the shared
  `SqlitePublishedNameDao` and `AgentService.leases()` broker into
  `ResolutionRoutes`: published names without an unexpired stored endpoint
  request a lease over the owning publisher's `/_agent` socket and relay the
  validated answer without persisting endpoints; service `onDemand` skips
  eager tunnel spawn/register until requested. Resolver lookup (#94): `phone-router-agent resolve
  <service> [--json]` loads directory URL and token from the same config/env,
  calls `GET /_resolve/<service>` with a 5 s bounded timeout, no redirects and
  a 1 MiB body cap, validates the lookup JSON fail-closed without echoing
  bodies, prints endpoint/provider/health/generation/expiry countdown plus
  numbered candidates in returned rank order (or the validated JSON with
  `--json`), never prints the token, and exits 0 ok / 1 error / 2 usage /
  3 not found / 4 unreachable / 5 auth failed (decision 0113). Candidate
  probing (#95, decision 0086): `resolve <service> --probe` walks returned
  candidates sequentially best-first with a 500 ms per-candidate timeout and
  2 s overall deadline, TCP connect for local kinds and bearer-free,
  redirect-free HTTP HEAD for tunnel/proxy-fallback, never probing
  endpoint/fallback or out-of-list hosts; results print chosen plus probe
  outcomes (`--probe --json` adds `chosen`/`probes`), and no reachable
  candidate exits 4. Prober keeps an in-memory cache keyed by
  service+candidate+generation (30 s negative, 5 s positive, capped by
  candidate expiry). WSS client (#89, decision 0085): `agent/client` dials
  `wss` (plain `ws` only for loopback/private/local hosts per config) to
  `/_agent` with the gadget bearer token, sends one supervised manifest per
  configured service (`prefer` the service provider, loopback upstream) and
  strictly parses admission/lease replies; error frames, malformed frames,
  refusals, 1008/protocol closes and 4xx handshakes stop fail-closed with
  typed errors, while transport drops reconnect with 1 s→30 s exponential
  backoff and jitter; answers pings, sends periodic pings, cancels promptly
  with context, and the CLI runs the live connection by default.
  Tunnel spawn/registration (#90, decision 0087): after admission
  `agent/client` starts one `agent/tunnel.Supervisor` per configured service
  using argv provider templates mirroring the Java runners (no shell
  interpolation; unsupported providers fail closed), parses and validates the
  endpoint with the server address rules, probes `GET http://127.0.0.1:<port>/`
  (< 500 healthy) or TCP-connects the local port for `protocol: tcp` services
  (Pinggy TCP, decision 0149) before sending the exact `{type:"register",
  service, provider, endpoint, expiresAt, candidates:[]}` frame (provider
  lifetime or 24 h fallback), re-registers live endpoints on transport
  reconnect, and
  restarts unexpected tunnel deaths with exponential backoff (1 s→30 s +
  jitter). Each process runs in its own process group; shutdown, terminal
  failures and server `revoke`/`teardown` commands kill the whole process tree
  (revoke/teardown mark the service disabled and send `command.ack`).
  Subscriber daemon (#96, decision 0088): `phone-router-agent daemon
  [--cache FILE]` runs `agent/subscriber`, which subscribes configured
  services on `/_events` with `since` from the cache, requires subscribed
  plus one snapshot before live events, applies only generation-monotonic
  endpoint changes, and persists a versioned cache file atomically (temp
  file + fsync + rename + dir fsync, mode 0600, no token). `endpoint.ack`
  is sent with `activeSessionsOnOld: 0` only after the cache fsync and an
  applied `handoverId`; duplicate/old generations are ignored with no ACK.
  Reconnect snapshots reconcile higher/equal generations, ignore lower
  positives and drop `generation: 0` services; stale unexpired cache reads
  carry age/stale warnings and expired entries fail closed. When WSS is
  down the daemon polls `/_resolve/<service>` at the poll interval as the
  pull fallback (no ACK), keeping cached entries until expiry.
- Heartbeat/rotation/orders (#91, decision 0115): per-service heartbeats every
  leaseWindow/3 with `{type:"heartbeat", service, generation, health}`, clock
  skew fallback for past/far `rotateBy`, reconnect+live re-registration on
  heartbeat/transport or deadline-rotation failure (Java has no heartbeat ACK),
  `rotate-now`/deadline replacement with ACK after new register and old process
  tree stop, `supervise` ordered provider failover before the command deadline,
  and per-service serialized rotations on the client lifecycle context.
  The subscriber daemon (#96) is a separate `phone-router-agent daemon` CLI
  mode; it is not spawned by the tunnel client.
  SSH ProxyCommand (#97, decision 0090; #397, decision 0181):
  `phone-router-agent ssh-proxy <service>` resolves the full service name
  fresh per connection, rejects expired lookups (exit 3) and stale repeated
  generations, keeps ranked direct TCP candidates plus a valid TCP endpoint
  (`tcp://host:port` or `host:port`), removes HTTP/HTTPS entries and
  deduplicates addresses, probes each target with a TCP connect and optional
  bounded SSH `SSH-2.0-` banner read, repeats failed probes up to three
  attempts in a 5 s budget, dials the chosen target and pipes stdin/stdout in
  Go (no `nc`/`socat`), waits for no client bytes before forwarding, fails
  closed exit 4 with no reachable target, and logs chosen kind/address to
  stderr without leaking the bearer token; strict `ssh.dir` and generic
  `ssh_config` examples, NixOS `sshClient` options and host key pinning
  guidance; see [ssh](ssh.md).
  SNI/Host local proxy (#330, decision 0151): `agent/localproxy` and
  `phone-router-agent local-proxy --listen 127.0.0.1:PORT [--suffix .dir]`
  bind loopback only, peek each connection for TLS ClientHello SNI or one
  HTTP/1.x Host, normalize the name and optionally strip the suffix to check
  the configured service allowlist, then look up the full normalized
  directory name at `/_resolve/<directory-name>` with the configured bearer
  token (decision 0162, #341). Configured services accept either the service
  label (`demo`) or full directory name (`demo.dir`); `--suffix` normalizes
  `dir` and `.dir` to `.dir` and defaults to `resolver.suffix` when omitted. It rejects expired or mismatched lookups and
  non-`http(s)` origins, probes the accepted endpoint lease before forwarding
  any client bytes (up to 3 adaptive attempts within 5 s, failed candidates
  never carry data; decision 0159, #338), and forwards bytes directly to the
  current endpoint lease (TLS->https raw passthrough when TLS termination is
  not configured; HTTP->http raw; HTTP->https verified TLS to the endpoint
  host; TLS->http rejected). With `--tls-cert-dir DIR` (decision 0172, #380)
  the proxy terminates client TLS for configured `.dir` names using
  `<name>.cert.pem`/`<name>.key.pem` leaf files validated against the local CA
  `ca-cert.pem` (leaf key mode 0600, validity, name, serverAuth and CA
  signature; missing/invalid files close before lookup or dial), requires the
  decrypted HTTP `Host` to match SNI, and forwards the decrypted HTTP request
  through the same probed endpoint lease path, including per-service
  `upstreamHostMode` Host rewriting for HTTPS leases; files reload per
  connection. Loopback port 443 uses `--listen 127.0.0.1:443` with host
  privilege or `CAP_NET_BIND_SERVICE`. Plain
  HTTP to an HTTPS lease preserves the client `Host` by default; per-service
  config `upstreamHostMode` (`preserve` default or `endpoint`) selects the
  upstream Host policy, and Pinggy HTTPS tunnel edges require `endpoint`
  because Pinggy closes connections with a foreign directory `Host` (#361).
  Absolute-form targets become origin-form, HTTP/1.0 with Host works, no-Host
  requests and TLS->http are rejected; decision 0164, #354).
  Malformed
  TLS/HTTP, missing/duplicate/mismatched Host, SNI-less TLS, CONNECT
  requests, unknown hosts and oversized heads close fail-closed; defaults are
  5 s sniff/dial timeouts, 5 s lookup timeout and 64 concurrent connections, cancellation
  closes the listener and active connections, and no token reaches endpoints or
  logs. Client-facing TLS names are decided in #339 (decision 0158): owned
  domain `<service>.<D>` / `registrar.<D>`, ACME DNS-01 `*.<D>` certificate.
  Local-proxy terminates client TLS for `.dir` names with local CA leaf files
  (#380, decision 0172) and verifies the endpoint hostname upstream on HTTPS
  leases; owned-domain ACME certificate loading, signed trust-bundle
  verification and pinning remain #378/#382 (decision 0165,
  [trust-bundle](trust-bundle.md); NixOS trust-store installation is
  implemented in #381, decision 0169, and CA rotation/revocation in #383,
  decision 0171).
  Egress proxy (#354, decisions 0163/0164): one shared opt-in
  `agent/egressproxy` HTTP CONNECT dialer serves resolver lease probes,
  local-proxy probe plus forwarding and resolver DoH. Rules and rationale are
  in decisions 0163/0164, the flow is
  [use case 6](../use-cases/06-egress-proxy/README.md), and the single example
  is `config/egress-proxy.json.example`.
  Resolver local DNS (#329, decision 0152): `phone-router-agent resolver`
  reads the optional `resolver` config block (`listen` loopback host:port,
  required `suffix`, `upstream` UDP `host:port` or DoH URL, `answer` IP
  default `127.0.0.1`; resolver-only configs may omit `services`), answers
  `<service>.<suffix>` A/AAAA from
  `GET /_resolve/<directory-name>` with a generation/expiry-fenced cache
  (30 s TTL, singleflight, unexpired stale fallback on directory unreachable,
  404 removes, auth/malformed fail closed; decision 0162, #341), probes each
  lease endpoint before caching it with bounded adaptive directory failure
  repeat and keeps an unexpired generation while a replacement probe fails
  (decision 0159, #338), forwards other names to upstream UDP or DoH URL
  through the shared egress dialer (DoH fails closed to SERVFAIL, uncached,
  no query names logged), and fails closed on malformed packets and
  non-loopback binds; see [resolver](resolver.md).
  Shared DNS wire codec (#335, decision 0154): `agent/dnswire` owns bounded
  question parsing, response/error encoding, upstream response validation and
  TCP framing for both `agent/resolver` and `agent/registrar`.
- Phone-unreachable behavior (#92, decision 0116): per-service rotation
  deadlines live on the client lifecycle seeded by the last admitted
  `rotateBy`/lease policy, so tunnels keep serving and rotate offline with the
  new endpoint queued as current (offline endpoint changes do not error); on
  reconnect the agent re-declares manifests and registers only the current
  endpoint per service (no stale replay) within the capped 1 s→30 s reconnect
  backoff, so retry/health logs stay throttled and long outages do not crash.
- Phone: Blackview XPLORE 2, Android 15, arm64, Termux; JDK 21, Go, adb, gh.

## Components
- Bottom navigation shell and Status screen (#270, decision 0130):
  `BottomNavigationBar` exposes the seven `AppScreen` destinations with
  unread counts; `core.ui.NavigationViewModel` holds active-screen state and
  labels; `MainActivity` swaps seven screen destinations while preserving
  existing views and saving the selected destination. The `Graph`
  destination hosts `GraphPanel`, `GraphCanvasView` and `GraphDiagramView`
  (#387 decision 0176, #388 decision 0173, #389 decision 0174, #390 decision 0175). `core.ui.StatusViewModel`/
  `StatusView` render directory health, domain, listening/health line, route
  health, Needs attention section tiles, confirmed kill switch and recent
  events from `AppStateSnapshot`; `core.ui.NgrokQuotaViewModel` renders the
  Status-only ngrok quota meter rows and bars from directory/account usage
  (20,000 requests / 1 GB per UTC month; per-provider quota stays on Providers;
  decision 0131). Header
  `synced` pill and live adb sync remain. Routes, Gadgets, Providers, Audit and
  Settings now host their dedicated screens; `SettingsPanel` (#274,
  decision 0137) uses clickable section tiles leading to reliability, adb
  surface, ngrok, domain, lifecycle and confirmed danger subpages.
  `AppTheme`/`styles.xml` supply the dark platform-view shell. Tests
  `StatusViewModelTest`, `NavigationViewModelTest`, `NavShellWiringTest` plus
  existing wiring tests. See [ui-shell](ui-shell.md).
- ngrok quota meter (#270/#294/#297, decisions 0131/0133/0135/0141):
  `core.ngrok.NgrokQuotaSnapshot`/`NgrokQuotaTracker` count ngrok
  control-plane requests and raw connection bytes per UTC month against the
  free 20,000 request / 1 GB limits and persist on dirty flush through
  `Store` (`NgrokUsageStore` writes `ngrok_usage_month/requests/bytes` prefs).
  `NgrokTrafficClassifier` selects only loopback requests with
  `X-Forwarded-For` or a configured-domain `Host`/`X-Forwarded-Host`;
  `NgrokUsageListener` implements `HttpServer.TrafficListener`, whose
  per-connection counting streams include request, response and streamed
  WebSocket/SSE bytes. `QuotaSource` SPI has `OAuthQuotaSource` (interactive
  PKCE OAuth), `PatQuotaSource` (scoped bearer token from app-private
  `ngrok_access_token`) and `LocalQuotaSource` (directory counter);
  `QuotaSourceSelection` (`quota_source` prefs `auto|oauth|pat|local`) orders
  `AUTO` as OAuth -> scoped PAT -> local, with explicit choices falling back
  local. `NgrokMcpClient` initializes a Streamable HTTP MCP session
  (`initialize` + `notifications/initialized`, protocol/session/Mcp-Method/
  Mcp-Name headers), then calls `platform_get_usage` with current-UTC-month
  `start_time`/`end_time` + context and `platform_get_limits` at
  `https://mcp.ngrok.com/mcp` over JSON/SSE (CRLF/CR/comments/BOM/arrays);
  `NgrokUsageParser` extracts HTTP requests, outbound bytes and TCP
  connections with plan limits from JSON/structuredContent/text tables and the
  official YAML-style meter report; HTTP 401 throws `NgrokMcpAuthException`
  for one OAuth refresh retry. OAuth (`NgrokOAuthDiscovery`,
  `NgrokOAuthClient`, `HttpsNgrokOAuthTransport`,
  `NgrokOAuthCallbackServer`, `NgrokOAuthFlow`, `OAuthTokens`,
  `OAuthTokenStore`) discovers RFC 9728 protected-resource metadata and
  login.ngrok.com authorization-server metadata, runs public PKCE S256
  authorization through the hosted Client ID Metadata Document
  `config/ngrok-oauth-client.json` and loopback callback
  `http://127.0.0.1:18787/oauth/callback` (preferred; falls back to an
  OS-assigned loopback port on the same path when 18787 is occupied, decision
  0146), stores access/refresh tokens
  app-privately in `NgrokOAuthTokenStore`, refreshes within 60 s of expiry or
  on 401 with rotating refresh tokens, clears on `invalid_grant`, fences
  revoke/clear races, and revokes remotely only if advertised. No dashboard
  cookies are used. `NgrokQuotaMonitor` runs `QuotaSourceChain`, caches the
  last successful fetch with source kind + timestamp in
  `NgrokQuotaCacheStore` prefs, ignores stale months/token-or-chain races,
  publishes `NgrokQuotaMeter` (`OAUTH`/`CACHED_OAUTH`,
  `SCOPED_PAT`/`CACHED_SCOPED_PAT`, `LOCAL_SELECTED`, `LOCAL_NO_TOKEN`,
  `LOCAL_OFFLINE` plus optional bounded token-free `fetchError`) to
  `AppStateStore.updateNgrokQuota`, which audits one `ngrok-quota-error`
  entry per new failure transition (`system` actor) without per-tick noise.
  `RouterService` wires the listener, OAuth client and monitor, runs chain
  reads on a single daemon executor from the 1 s tick (start/source/token
  change including a credential generation bump on OAuth/PAT updates, 5 min
  refresh, 1 min retry), logs failure reasons, flushes local counts and shuts
  the executor down on stop/destroy. SettingsPanel's Ngrok account usage
  subpage has the quota-source spinner + Save, Connect ngrok OAuth and
  Revoke / clear OAuth buttons with status text (pending, connected, not
  connected, and persistent token-free `OAuth: failed - <reason>`), a
  password PAT field/clear button, and documents the exact adb push path
  `/sdcard/Android/data/dev.mbanucu.phonerouter/files/ngrok-token`;
  `NgrokTokenStore` imports the file on app start/resume via
  `NgrokTokenImporter`, stores it app-privately, deletes the external file and
  audits only redacted `set-ngrok-token`. Status renders account source or
  labeled local fallback with fetched timestamp, request/byte/TCP meter bars
  and an explicit `Fetch error:` line when present; route health comes from
  real services. Covered by `NgrokQuotaTest`, `NgrokMcpClientTest`,
  `NgrokMcpServerTest`, `NgrokOAuthTest`, `NgrokOAuthServerTest`,
  `QuotaSourceTest`, `NgrokQuotaMonitorTest`, `NgrokTokenTest`,
  `NgrokQuotaViewModelTest`, `NgrokMcpWiringTest`, `ServerSettingsTest`,
  `AppStateStoreTest`, `AuditActionTest`, `AuditExportTest` and
  `NavShellWiringTest`.
- Shared app state store (#269, decision 0127): Android-free
  `core.state.AppStateStore` is the single source of truth for `AppStateSnapshot`
  (running/kill switch, service list, quota, token view, gadgets, bounded recent
  `AppChange` events, per-screen unread badges, sequence). UI and adb callers go
  through actor-tagged operations (`ChangeActor.UI`/`ADB`) exposed by
  `RouterService`; observers get immutable snapshots outside state locks and a
  failing observer does not block others. Gadget issue/revoke and directory-token
  rotation record actor-tagged audit entries, and `MainActivity` renders from
  the snapshot with live badge, recent-events list and adb toast; the six
  bottom navigation destinations were built on this store in #270. See
  [app-state](app-state.md).
- Shell-only adb control surface (#266, decision 0124):
  `ShellControlProvider` (exported `content://dev.mbanucu.phonerouter.control`
  with `android.permission.DUMP` and a `Binder.getCallingUid` shell/root
  check) delegates to Android-free `core.control.ShellControl` for status,
  list, list-routes, route create/update/delete, domain set, gadget
  create/revoke, directory-token rotate, start/stop, leak-rotate and
  kill-switch on/off; operations reuse `RouterService` shared state and
  results come back as string extras with plaintext tokens only in adb
  result extras and never logged. Route CRUD reuses shared `RouteConflicts`
  and `RouterHandler` persistence; `set-domain` shares
  `RouterService.saveDirectoryDomain` with Settings and records
  actor-tagged `create-route`/`update-route`/`delete-route`/`set-domain`
  audit/events (decision 0148). `RouterService` is also exported with
  `android.permission.DUMP` so shell can cold-start or re-enable it via
  `am start-foreground-service` (Android 12+ blocks background FGS starts
  from the app). Shared `core.state.AppStateStore` (#269) replaced the earlier
  `ChangeHub` and carries snapshots, change events, badges and actor tags;
  `MainActivity` renders from it and observes changes, keeping an open or
  later-opened UI synced with adb actions. Exact `adb shell content call`
  commands and examples are in [adb-control](adb-control.md). Covered by
  `ShellControlTest`, `TokenManagementViewModelTest` and
  `AdbControlWiringTest`.
- Admin UI service list / Routes (#99/#271, decisions 0117/0132):
  `core.ui.ServiceCatalog` joins `SqliteRouteDao` routes and `SqliteEndpointDao`
  endpoints into a sorted immutable snapshot (route-only services show no
  endpoint; endpoint-only services default `shortcutMode` to `auto`; entries
  also carry the full `Optional<Route>` so the Routes screen can render config
  and detail from the shared snapshot). `RouterService`'s existing 1 s rotation
  thread publishes the snapshot into the shared `AppStateStore`
  (`updateServices`), clearing it to empty on query failure and on stop/destroy;
  `MainActivity` refreshes `RoutesPanel` from the store snapshot on observe,
  resume and its one-second poll, and `core.ui.RoutesViewModel` renders
  clickable list tiles (health dot/tag, path, provider, generation, endpoint;
  local-only says `LAN shortcut · no public endpoint`), route detail with
  ranked resolution candidates and expiry/health/provider, and a resolve
  preview without gadget identity or tokens. Offline configured routes stay
  visible while the directory is stopped. Covered by `RoutesViewModelTest`,
  `RoutesNavigationTest`, `ServiceCatalogTest`, `ServiceListWiringTest` and
  `RoutesScreenWiringTest`.
- Admin UI provider quota/health + audit viewer/export (#102/#273, decisions
  0097/0136): `core.ui.ProviderQuotaCatalog` joins `TunnelProviderRegistry`
  capabilities and combined registry/endpoint health with
  `SqliteEndpointDao` current endpoint counts into `ProviderQuotaEntry`
  (provider, active services, capabilities, `EndpointHealth`).
  `RouterService` publishes the provider-sorted `ProviderQuotaSnapshot` from
  the 1 s rotation tick into the shared `AppStateStore` (`updateQuota`) and
  clears it on stop/destroy; `ProvidersViewModel`/`ProvidersPanel` render
  clickable provider tiles only (`active`/`degraded`/`standby`/`not
  configured`, control-plane ngrok labeled from `NgrokQuotaMeter`, per-
  provider active endpoints + honest `quota: unknown` + capability notes) and
  a detail page with overview, quota/usage, serving routes, observed health
  history, configuration and copy-hostname/view-routes/audit actions.
  `core.ui.AuditLogViewModel` pages newest-first with one-tap
  `AuditCategory` filters (All/Routes/Tokens/Auth/System); `AuditExport`
  redacts retained entries across pages with the active filter;
  `AuditLogPanel` provides actor-tagged entry cards (`actor: ui|adb|...`),
  `Load older entries` paging, header Export (share/file save), and refreshes
  from the shared store when adb actions land. `ShellControl.status` exposes
  provider health/quota JSON for adb parity. Covered by
  `ProviderQuotaViewModelTest`, `ProviderQuotaCatalogTest`,
  `ProvidersViewModelTest`, `ProvidersNavigationTest`,
  `ProviderAuditEntriesTest`, `ProvidersScreenWiringTest`,
  `AuditLogViewModelTest`, `AuditExportTest`, `AuditUiWiringTest` and
  `ShellControlTest`.
- Admin UI add/edit routes (#100, decision 0094): `core.ui.RouteForm` and
  `RouteFormValidator` mirror `Route`/admin-API boundary rules fail-closed
  through shared `RegistryValidation` and enum wire parsing, collecting
  field errors; `RouteTemplates.all()` offers the five design templates
  (herdr ttyd, SSH NixOS bore, SSH Termux Pinggy, website Cloudflare Quick,
  phone-app HTTP directory JSON) as form presets only and never seeds them
  (fresh `RegistryDatabase` has no routes). `RouteEditorViewModel` validates
  conflicts (duplicate name/publicPath, renamed edit, missing edit/delete)
  and persists creates/edits/deletes through `SqliteRouteDao`.
  `RoutesPanel` drives list -> detail -> editor navigation
  (`core.ui.RoutesNavigation`); list tiles are clickable-only (no row
  buttons), detail shows endpoint/health/expiry/provider and ranked candidates
  plus Edit / Rotate endpoint now / Test resolve, and `RouteEditorPanel`
  groups the fields under Basics, Tunnel, Handover and Access cards with
  presets shown only when creating (form-only, never seeded) and
  `Delete route...` at the bottom behind an `AlertDialog` confirmation.
  `MainActivity` owns `RegistryDatabase`/view model, refreshes through the
  shared state snapshot and closes the DB on destroy. Changes commit through
  the DAO and the existing 1 s `RouterService` catalog refresh sees them on the
  next tick; per-route rotation (`RouterService.rotateRoute`,
  `RouterHandler.rotateService`) rotates a managed tunnel or orders agent
  `rotate-now` and records a `rotate-route` audit/event/badge (also exposed to
  adb as `rotate`; `list-routes` lists route config JSON with `upstream` and
  `notes`; adb `create-route`/`update-route`/`delete-route` reuse the same
  `RouteConflicts` rules and `RouteEditorViewModel`/admin/normalize checks,
  decision 0148). Covered by
  `RouteFormValidatorTest`, `RouteTemplatesTest`,
  `RouteEditorViewModelTest`, `RouteEditorWiringTest`, `RouteUiWiringTest`,
  `RoutesScreenWiringTest`, `RouteRotationTest` and `ShellControlTest`.
- Leak rotation and kill switch (#105, decision 0120):
  `core.LeakRotation` is the Android-free one-tap leak response: it calls
  `TunnelRotationLoop.rotateAllOnLeak` for every active managed tunnel (LEAK
  handovers retire old endpoints immediately, isolated per service) and
  `AgentService.rotateAll` to order `rotate-now` to every agent-owned
  endpoint, then audits `rotate-all` per service and fires a critical `leak`
  alert (`directory`, `leak-rotate-all`). `core.KillSwitch` persists the
  engaged flag first through its `Store` port, stops phone-managed tunnels
  and withdraws endpoints, orders `teardown` to agent-owned endpoints and
  withdraws them (`AgentService.teardownAll`), stops directory listeners,
  audits `kill-switch` and fires a critical `leak` alert (`kill-switch-engaged`);
  `reenable` clears the flag, audits `reenable` and fires an info `rotation`
  alert (`kill-switch-reenabled`). `KillSwitch.shouldRestartOnBoot` requires
  the service to have been running and the kill flag off. `RouterHandler`
  exposes `rotateAllOnLeak(now)` and `killSwitch(store, stopDirectoryListeners)`
  wired to supervisor, agents, audit, alerts and the listener hook;
  `RouterService` publishes the handler for `rotateAllOnLeak()`, handles
  `ACTION_KILL` and `ACTION_REENABLE`, refuses starts while killed, and
  `KillSwitchStore` persists `kill_switch_engaged` in settings preferences
  with synchronous fail-closed commit; `BootReceiver` honors it.
  `Status` keeps the confirmed kill switch plus re-enable and `SettingsPanel`
  (#274) adds the separated danger zone with confirmed rotate-all/leak-rotate,
  kill switch and re-enable, disabling Start while killed. Covered by `LeakRotationTest`,
  `KillSwitchTest`, `EmergencyAgentOrdersTest`, `TunnelRotationLoopTest`,
  `AuditActionTest`, `EmergencyControlsWiringTest` and `KillSwitchWiringTest`.
- Service boot restart and battery exemption (#103, decision 0096):
  `core.BootRestart` persists a `service_was_running` flag through a `Store`
  port; `RouterService` records started after successful server startup and
  stopped on explicit Stop or startup failure (not in `onDestroy`, so system
  kills still restart), and `BootReceiver` listens only for
  `BOOT_COMPLETED` and starts the foreground service with `ACTION_START`
  only when the flag is true and the `BootRestartPreference` switch
  (`boot_restart_enabled`, default enabled) is on. `BootRestartStore` is the
  SharedPreferences adapter implementing both stores with synchronous
  fail-closed commits. `core.BatteryExemptionStatus` maps
  `isIgnoringBatteryOptimizations` to `EXEMPT`/`OPTIMIZED` status text and
  whether the UI still needs a request; `SettingsPanel` (#274) shows that
  status, hides/disables the request button when exempt and launches
  `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` for the app package
  with a general battery-settings fallback. Manifest adds only
  `RECEIVE_BOOT_COMPLETED` and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`;
  `BootReceiver` is `exported="false"`. Covered by `BootRestartTest`,
  `BootRestartPreferenceTest`, `BatteryExemptionStatusTest`,
  `BatteryBootWiringTest` and `SettingsScreenWiringTest`.
- Admin UI token management (#101, decision 0095): `core.auth.GadgetTokens`
  is the shared gadget token service for HTTP admin revocation and the UI:
  lists hash-free `GadgetSummary` entries, issues a `GadgetToken` whose
  plaintext is returned once (`IssuedGadgetToken`, redacted `toString`) and
  stores only its hash, revokes an old token's live sessions before replacing
  it, and revokes gadgets through `GadgetRevocation`, event-hub socket closure
  and agent revocation. `core.ui.TokenManagementViewModel` owns gadget
  create/list/revoke/dismiss state plus directory token provisioning and
  rotation, keeping newly shown plaintext only in memory; `RouterService`
  attaches it to the shared `AppStateStore` and exposes actor-tagged
  create/revoke/rotate/dismiss actions, refreshing on the 1 s tick and
  detaching on stop. Directory token plaintext is shown once in the UI and is
  no longer logged. `MainActivity` renders the store token snapshot with
  gadget name input, provider
  spinner, create/revoke/copy/dismiss/rotate buttons, an `AlertDialog` revoke
  confirmation warning that endpoints and live sessions terminate, and
  clipboard copy via `ClipboardManager`. Covered by `GadgetTokensTest`,
  `SqliteGadgetDaoTest`, `AdminGadgetsTest`, `GadgetTokensHandlerTest`,
  `DirectoryTokenProvisionerTest`, `TokenManagementViewModelTest` and
  `TokenManagementWiringTest`.
- RouterService: foreground service hosting HttpServer. Port and bind mode
  come from `settings` SharedPreferences and apply on restart: `bind_mode`
  defaults to `loopback` (`127.0.0.1`); `lan` and `hotspot` no longer bind
  `0.0.0.0` and also report the loopback base address (LAN access comes from
  the dynamic per-address LAN directory listeners, #81); invalid values fall
  back to `loopback`. The debug variant is debuggable so `adb run-as` can set
  prefs; the release APK is not debuggable (#164).
- HTTP connection limits (#163, #220): `HttpServer` worker threads are capped
  at `MAX_CONNECTIONS = 64` by a `ThreadPoolExecutor` over a `SynchronousQueue`
  (daemon `http-connection-N` threads, 30 s idle timeout) and each client
  identity (`ClientIdentity.of`, first `X-Forwarded-For` behind loopback else
  peer) is capped at 16 active connections. Connections beyond either cap get
  `503 Service Unavailable` and close. Request reads enforce the 5 s per-read
  socket timeout plus an absolute 5 s `DeadlineInputStream` request deadline so
  trickled headers cannot hold a worker (slowloris). The HTTP parser rejects
  `Transfer-Encoding` (501) rather than ignoring chunked bodies, rejects
  duplicate `Content-Length` headers even when case differs (400), validates
  header names as tokens and values as control-free, and normalizes names to
  lowercase. `scripts/load_test.sh` holds 80 slow connections against the phone
  and verifies worker threads stay at or below 64 and the over-cap request gets
  503. The same `BufferedInputStream` used for parsing is passed to
  `WebSocketConnection` after 101 so bytes coalesced with the upgrade request
  are not lost; WebSockets use a 30 s idle timeout that sends a ping and closes
  1001 when no pong/frame arrives.
- JSON parsing (`core.json`): nesting is capped at 64 containers; deeper input
  throws `JsonException` instead of recursing into `StackOverflowError`.
- core.RouterHandler: routes GET /_health, delegates /_admin/export and
  /_admin/import to core.admin.RegistryTransfer, rate limits the
  directory/redirect surface per client identity (`ClientIdentity.of`: first
  `X-Forwarded-For` address from the loopback proxy, else socket peer) with
  `core.rate.TokenBucketRateLimiter` (default burst 10, refill 1 token/s;
  429 + `Retry-After` when empty; `/_health` and `/_admin*` exempt), and
  delegates the rest to core.admin.AdminRoutes. It takes the `SqlDatabase`
  port and builds the DAOs it needs. `HttpServer` fills
  `Request.remoteAddress()` from the socket peer.
- Admin routes API (T1.3.5): `/_admin/routes` CRUD backed by
  `SqliteRouteDao` (`GET`/`POST` on the collection, `GET`/`PUT`/`DELETE`
  under `/<name>`; 201/200/204/400/404/405/409). `RouterService` owns the
  `RegistryDatabase` and closes it with the HTTP server; directory
  `TokenAuth` guards `/_admin`.
- Registry export/import (T1.3.6): `GET /_admin/export` returns
  `{"routes":[...],"endpoints":[...]}` (routes by name, endpoints by
  service). `POST /_admin/import` accepts the same document and upserts
  routes by name and endpoints by service in one transaction (unlisted
  entries stay; endpoint generations are restored unchanged; `publicPath`
  clash with another route returns 409; invalid JSON 400; other methods 405).
- Registry (M1.3): routes + endpoints with generations and leases. Data
  records `Route`, `Endpoint`, `Candidate`, `Gadget` and BRIEF wire enums live
  in `core.registry` with zero-dependency JSON (`core.json`).
  Persistence uses the `core.sql.SqlDatabase` port (`SqlRow` rows +
  `transaction` callback) so DAOs stay Android-free. `RegistrySchema` owns the
  SQLite DDL; `SqliteRouteDao` does route CRUD, storing enum wire values as
  text (name primary key, `public_path` unique). `SqliteEndpointDao` keeps one
  current endpoint per service in `endpoints` (candidates as a JSON array
  column); `flip` replaces it and increments the service generation in one
  atomic transaction (new service starts at generation 1). A proposal with a
  generation older than the stored one is rejected with
  `StaleGenerationException` (fencing) and leaves the row unchanged; a
  proposal or adopt claim from a different gadget than the stored owner is
  rejected with `OwnershipConflictException`. Addresses (endpoint, fallback,
  candidates) must be `http(s)://host[:port]` or `host:port` TCP with no
  whitespace/control/CR/LF. `SqliteEndpointDao` also lists all endpoints by
  service and restores an endpoint with its stored generation for the
  explicit administrative import path (bypassing ownership). `SqliteRouteDao` also
  looks up routes by unique `public_path` for admin conflict checks. Android adapters
  (`db.RegistryDatabase` version 3, `db.AndroidSqlDatabase`; additive
  `IF NOT EXISTS` upgrade) bind the port to Android SQLite. JVM tests drive
  the same SQL through the `sqlite3` CLI against real SQLite.
- Gadget tokens (T1.4.1): `core.auth.GadgetToken` generates a random
  device token and returns its SHA-256 hash for storage (`Gadget.tokenHash`);
  the raw token is never stored. `verify(token, storedHash)` recomputes the
  digest and compares in constant time. Token auth middleware (T1.4.2) guards
  `/_admin` (exact prefix or `/_admin/<rest>`, query ignored) and requires
  `Authorization: Bearer <token>`; missing, malformed, or unknown tokens get
  401 with `WWW-Authenticate: Bearer` and no delegate call. `/_health` and the
  other endpoint surfaces stay outside directory `TokenAuth`: `/_agent` and
  `/_events` enforce per-gadget tokens themselves, and `/_resolve` follows the
  wiki contract (unauthenticated filtered lookup, directory or gadget bearer
  authorizes local candidates). Decision 0076. Failed directory admin auth
  attempts are throttled by `core.rate.FailedAuthThrottle` (global plus
  per-identity buckets, 429 + `Retry-After`; successful tokens never consume or
  are blocked by failure budgets). `TokenAuth` takes a `TokenVerifier` port;
  `RouterService` verifies via `GadgetToken.verify` against the SHA-256 hash in
  `settings` prefs key `auth_token_hash` (missing/blank hash fails closed).
  `core.auth.DirectoryTokenProvisioner` provisions that hash on first start
  (32-byte SecureRandom token, hash only stored, plaintext shown once in the
  token management UI, never logged, never reissued while the hash exists);
  `DirectoryTokenProvisioner.rotate` generates a fresh hash/token pair for
  the UI rotate action, invalidating the old token. `SqliteGadgetDao`
  persists gadgets in the `gadgets` table (`name`, `provider`, `token_hash`;
  empty string when absent) and supports sorted listing and upsert-by-name;
  `RegistryDatabase` is version 3.
- Gadget revocation (T1.4.3, #220): `core.auth.GadgetRevocation` clears a
  gadget's token hash and withdraws every endpoint owned by that gadget in one
  transaction (`SqliteEndpointDao.withdrawByGadget` deletes its endpoint
  rows). Admin endpoint `POST /_admin/gadgets/<name>/revoke` returns the
  revoked gadget JSON (tokenHash omitted, and `Gadget.toJson` never emits
  tokenHash); unknown gadget 404, other methods 405 (`Allow: POST`).
  Revocation audits `revoke`/`withdraw`, publishes `endpoint.retired`
  events, and closes every live `/_events` WebSocket and `/_events/sse`
  subscription owned by the revoked token hash (closing the underlying socket
  and waking SSE keep-alive); withdrawing deletes the rows, so a re-registration
  starts again at generation 1 (safe while the revoked token cannot
  authenticate).
- Directory login (T1.4.4): `RouterService` wraps the directory handler as
  `TokenAuth(LoginPage(BrowserAuth(RouterHandler)))`. `core.auth.LoginPage`
  serves `GET /_login` (HTML token form with a safe `next` field) and
  `POST /_login` (form field `token` checked by `TokenVerifier`; success is
  `303 See Other` to `next` with `Set-Cookie: phone_router_session=...;
  Path=/; HttpOnly; Secure; SameSite=Lax; Max-Age=43200`; a wrong or missing token
  returns 401 with the form and no cookie; malformed body 400; other
  methods 405 `Allow: GET, POST`). Failed token submissions consume the shared
  `FailedAuthThrottle` and return 429 with `Retry-After` once the global or
  per-identity bucket is empty; a valid token still logs in while failure
  buckets are exhausted. `core.auth.SessionStore` keeps random
  32-byte URL-safe sessions in memory with a 12 h default lifetime (reset on
  service restart). `core.auth.BrowserAuth` looks up the route auth mode by
  the first path segment, so deep paths share the guard: internal `/_...`
  paths pass to their own guards, `public` routes pass without a session,
  unknown paths and routes without a valid session cookie get the same plain
  `404 Not Found` (fail-closed; no delegate call); query strings do not
  bypass the guard. `Route.publicPath` must be a single `/<segment>` that does
  not start with `_` and contains no whitespace/control/query characters.
  Decision 0077.
- Agent shortcut candidates (#78): `core.shortcut.AgentCandidatePublisher`
  publishes agent-registered LAN/overlay candidates (via `AgentCandidateSource`
  + `CandidatePublisher`) into the current endpoint's candidate list with
  `SqliteEndpointDao.updateCandidates` (one `candidates` column update, no
  generation flip), preserving candidates from other sources; `withdraw`
  removes the previous agent candidates. Resolution returns them to
  authorized callers; decision 0074.
- Resolution lookup (T1.5.1): `core.resolution.ResolutionRoutes` serves
  `GET /_resolve/<service>` with the endpoint JSON minus internals (`gadget`,
  `tunnelOwner`, `leaseExpiresAt`). It is not behind directory `TokenAuth`;
  authorized callers (valid `Authorization: Bearer` directory or per-gadget
  token via `TokenVerifier`) get all candidates, unauthorized callers get only
  non-local candidates (`tunnel`, `proxy-fallback`), local ones (`loopback`,
  `lan`, `hotspot`, `usb`, `overlay`) are filtered out. `shortcutMode=never`
  hides local candidates from everyone; `local-only` omits
  `endpoint`/`fallback`, filters non-local candidates and returns 404 to
  unauthorized callers. Unknown service or an endpoint whose lease or expiry is
  at or before now returns 404; expired candidates are omitted. Non-GET 405.
- Resolution overlap (T1.5.2): `core.resolution.OverlapResponse` builds the
  `{primary, fallback, retireAfter}` answer from two endpoint generations of
  one service: newer generation is primary, older is fallback, and the older
  endpoint's expiry is `retireAfter`.
- Redirect route (T1.5.3): `core.resolution.RedirectRoutes` serves
  `GET /<service>` for one top-level segment that does not start with `/_`.
  It fails closed with 404 unless a route exists with `publicPath=/<service>`,
  status `active`, resolution `redirect`, and shortcut mode allowing a tunnel
  (not `local-only`),
  and the current endpoint is present, unexpired (lease and endpoint expiry
  checked at read) and an http(s) URL. It returns `302 Found` with `Location`
  set to the current endpoint from `SqliteEndpointDao`; a request query string
  is kept on the `Location`. Unknown service 404, non-GET 405 with
  `Allow: GET`. Deep paths map (`/herdr/docs/guide` →
  `<endpoint>/docs/guide`) with the query string kept (T1.5.4, #33); the
  service is the first segment. Browser access is guarded by directory login
  (T1.4.4) unless the route auth is `public`.
- Audit log (T1.5.5): `core.audit` holds `AuditAction`
  (`resolve|redirect|register|select-provider|withdraw|revoke|import`),
  `AuditEntry`, and `SqliteAuditDao` over the `audit_log` table
  (`RegistryDatabase` v3). `SqliteEndpointDao.flip` writes a `register` row
  in the same transaction (actor = gadget, generation = stored generation).
  Withdrawals by service/gadget/expiry write `withdraw` rows and
  `endpoint.retired` events; revocation writes `revoke`; registry import
  writes `import` rows and `endpoint.changed` events (published after
  commit). `ResolutionRoutes` and `RedirectRoutes` write `resolve`/`redirect`
  rows with the request peer address as actor and the endpoint generation.
  The log retains at most 1000 rows (oldest pruned on append). `GET
  /_admin/audit` returns rows as a JSON array in append order with validated
  `limit` (default 100, max 1000) and `offset` query pagination; malformed
  page parameters return 400, non-GET 405. Decision 0077.
- Agent WebSocket upgrade (T2.1.1): `core.http.WebSocketHandshake` validates
  RFC 6455 upgrade requests and computes `Sec-WebSocket-Accept`; a valid
  request gets `101 Switching Protocols` whose `Response` carries a
  `WebSocketHandler`, and `HttpServer` runs that handler on the same socket
  after writing the head (no `Content-Length`/`Connection: close`, socket
  timeout disabled). `core.http.WebSocketConnection`/`WebSocketFrame` read
  masked client frames (max 1 MiB; violations close 1002/1009) and write
  unmasked server frames. `core.agent.AgentEndpoint` serves `GET /_agent`:
  non-upgrade or wrong-version requests get `426 Upgrade Required` with
  `Sec-WebSocket-Version: 13`, a missing key gets 400, a missing bearer gets
  401, and an unknown gadget bearer upgrades then closes 1008 without
  connecting a command sink; a known gadget token registers the command
  channel sink and dispatches protocol messages (`manifest`, `register`,
  `reconnect`, `heartbeat`, `command.ack`); unknown/malformed types get an
  error frame and close 1002/1003; ping gets pong and close gets 1000. TLS
  terminates at ngrok; the phone side is plain `ws`. `AgentService` wires
  admission, registration, heartbeat, reconnect, command deadlines and
  lease expiry; `RouterHandler.tick` runs rotations plus agent sweeps from
  the 1 s `RouterService` thread.
- Agent manifest admission (T2.1.2): `core.agent.AgentManifest` parses
  `{service, tunnelOwner, prefer[], constraints, upstream}` (omitted
  `tunnelOwner` defaults to `supervised`; `prefer`/`constraints` default
  empty). `core.agent.ManifestAdmission` admits against locality policy and
  returns `LeaseIssued` (`TunnelLease {leaseId, generation, rotateBy}`) or
  `AdmissionRefused`. Phone-managed owners (`supervised`, `phone`) are
  refused unless the upstream host is loopback; `service` owners may use
  remote upstreams. Lease generation is current generation + 1; default
  lease window is 15 minutes. Decision JSON is
  `{"admitted":true,"lease":{...}}` or `{"admitted":false,"reason":"..."}`.
  Transport-free core; wired through `AgentEndpoint` `manifest` dispatch and
  `AgentService` admission (decision 0079).
- Agent endpoint registration (T2.1.3): `core.agent.RegisterEndpointMessage`
  parses `{service, provider, endpoint, expiresAt, candidates[]}`.
  `core.agent.AdmittedAgent` groups the admitted gadget, tunnel owner, and
  lease. `core.agent.EndpointRegistrar` builds the endpoint proposal from the
  message and lease (generation = lease generation, `leaseExpiresAt` =
  `rotateBy`, health `unknown`) and calls `SqliteEndpointDao.flip`, so
  `/_resolve/<service>` returns the registered endpoint and a stale lease
  is rejected with `StaleGenerationException`.
- Agent heartbeat and lease expiry (T2.1.4): `core.agent.HeartbeatMessage`
  parses `{service, generation, health}`. `core.agent.LeaseHeartbeat` extends
  the current generation's lease from now for the 15 min window and records
  health; unknown services, stale generations, and expired leases return
  `Optional.empty` without changing the row (`SqliteEndpointDao.renewLease`,
  one fenced SQL update via `core.registry.LeaseUpdate`). `core.agent.LeaseExpiry`
  withdraws endpoints whose lease expired at or before now
  (`SqliteEndpointDao.withdrawExpired`), so `/_resolve/<service>` returns 404
  after expiry even if the tunnel is still up. Reads fail closed immediately
  when the lease/endpoint is expired, and `RouterService`'s existing 1 s tick
  runs `RouterHandler.withdrawExpiredLeases()` so rows are withdrawn on time.
  Transport-free core; `AgentEndpoint` dispatches `heartbeat` and the 1 s
  tick sweeps expired leases (decision 0079).
- Agent reconnect reconciliation (T2.1.5): `core.agent.ReconnectReconciler`
  reconciles a re-registration (`RegisterEndpointMessage` plus the existing
  `AdmittedAgent` lease) on reconnect. `ReconcileOutcome` is `EndpointKept`
  (same gadget, provider, tunnelOwner, endpoint at the same generation: no
  write, no audit, generation unchanged), `EndpointRotated` (same generation
  but changed tunnel: `flip` advances only that service), or
  `EndpointAdopted` (claimed generation higher or no row: `SqliteEndpointDao.adopt`
  stores it unchanged with a register audit row). A lower claim throws
  `StaleGenerationException` and a same-generation different gadget throws
  `OwnershipConflictException`. Reconnecting several services keeps each
  matching generation (no mass rotation); `scripts/verify-reconnect.sh`
  drives a reconnect of two services against real SQLite and checks the
  generations stay sane.
- Events subscribe (T2.2.1): `GET /_events` upgrades to WebSocket behind the
  bearer token; the first text message `{services:[...]}` is checked per
  service by `core.events.ServiceAcl` (`GadgetServiceAcl` allows only the
  services owned by the token's gadget via `gadgets.token_hash` and
  `endpoints.gadget`). Unauthorized services are refused as a whole with an
  `error` frame (`code: forbidden`, `service`) and close 1008; allowed
  subscriptions get `{"type":"subscribed","services":[...]}`. Malformed
  subscribe gets `bad_request` + close 1002 (binary 1003).
  `scripts/verify-events-subscribe.py` verifies 401, refusal and optional
  allowed subscribe on a live endpoint.
- Events snapshot (T2.2.2): `core.events.EventSnapshot` builds the
  `{"type":"snapshot","services":[...]}` message sent immediately after
  the `subscribed` ack, before any event. Requested services are
  deduplicated and sorted; each
  present service carries its current endpoint's lookup fields (service,
  generation, provider, endpoint, issuedAt, expiresAt, health, optional
  fallback, candidates) and omits internals (`gadget`, `tunnelOwner`,
  `leaseExpiresAt`). A subscribed service without a current endpoint is
  reported with `generation: 0`. Only subscribed services are read, so
  other services never leak. `scripts/verify-events-subscribe.py` asserts
  the snapshot frame arrives right after the subscribe ack.
- Events replay (T2.2.4): `SqliteEndpointDao.flip` records one
  `endpoint.changed` entry in the `event_log` table in the same transaction.
  `core.events.SqliteEventLog` implements the `EventReplay` port, uses the
  autoincrement id returned by `INSERT ... RETURNING id` as `seq` (no racy
  follow-up lookup), and keeps the latest 1000 events within 24 h
  (pruned on each append). Subscribe accepts optional
  `since:{service:generation}` (non-blank names, non-negative integers;
  malformed gets `bad_request` + close 1002). After the `subscribed` ack and
  snapshot, `EventsEndpoint` replays missed events for subscribed services
  whose generation is above the client's cursor, in `seq` order; a service
  with no cursor entry replays nothing. Replayed frames carry type/service/
  generation/endpoint/provider/issuedAt/expiresAt/health/fallback?/
  candidates/seq and omit internals. `RegistryDatabase` is version 5.
- Events push (T2.2.3, #220): `core.events.EventHub` fans out committed
  `EndpointEvent`s per service to subscriptions created by `EventsEndpoint`
  after the snapshot; it implements `EndpointEventPublisher`, gives each
  subscriber a bounded queue (64 pending events, drop on overflow) with its own
  daemon writer thread, and drops a dead sink without blocking the others or
  holding the publisher beyond a short 100 ms fast-delivery wait. `SqliteEndpointDao`
  takes an optional `EndpointEventPublisher` and publishes the event recorded
  by the flip transaction only after commit (stale or rolled-back flips do not
  notify). `EventsEndpoint` registers the deferred live subscription before
  replaying missed events and activates it after ack/snapshot/replay, dropping
  queued live frames whose `seq` was already replayed, so a flip cannot fall
  between snapshot and subscribe or duplicate. Subscription creation records
  the owner gadget token hash so revocation closes its live socket.
  `RouterHandler` shares one hub between its endpoint DAO and `EventsEndpoint`.
  `scripts/verify-events-push.sh` subscribes with `scripts/verify-events-push.py`,
  triggers a local flip, and the script receives `endpoint.changed`
  (generation 2) after the snapshot.
- Events snapshot fallback (T2.2.5): prune raises a per-service
  `event_log_floor` to the highest pruned generation; a `since` cursor
  below that floor returns no events for the service and marks its
  snapshot entry `resync: true`, while in-window and other services
  replay normally. `RegistryDatabase` is version 5. `EventReplayLogTest`
  and `EventsReplayTest` cover the fallback.
- Events SSE variant (T2.2.6, #220): `POST /_events/ticket` behind the bearer
  token issues a random single-use ticket bound to the token for 60 s
  (`core.events.SseTicketStore`, in memory) as `{ticket, expiresAt}` with
  `Cache-Control: no-store`. `GET /_events/sse` takes `ticket`, repeated
  `service=<name>` and optional `since=<service>:<generation>` query
  parameters; `TokenAuth` skips the bearer header only for that exact path,
  and `SseEndpoint` redeems the ticket (401), validates the subscription
  (400) and enforces the same per-service ACL (403). A successful request
  returns `text/event-stream` written without `Content-Length` or
  `Connection: close` through `core.http.StreamHandler` and
  `Response.streaming`. The stream registers its deferred `EventHub`
  subscription before replay, sends `event: snapshot` first (marked
  `resync: true` when the replay cursor fell out of the window), replays
  missed events as `id`/`event`/`data` frames, activates live delivery with
  replayed `seq` dedupe, and keeps `: keep-alive` comments every 15 s.
  Revocation closes the subscription, closes the output stream and wakes the
  keep-alive wait so the worker exits. `scripts/verify-events-sse.sh` issues a
  ticket with curl, streams with `curl -N` and asserts snapshot plus
  `endpoint.changed`.
- Webhook event POST (T2.4.1): `core.webhook.WebhookPoster` POSTs event JSON
  with `Content-Type: application/json; charset=utf-8`,
  `X-Phone-Router-Timestamp` (epoch seconds) and
  `X-Phone-Router-Signature: sha256=<hex>`. `WebhookSignature` computes
  HMAC-SHA256 over `<timestamp>.<body>` and matches constant-time; the
  timestamp is bound to the request. Connect/read timeouts are 5 s, a 2xx
  status is accepted (`WebhookResult.accepted`), and network errors throw
  `IOException`. `WebhookHmacTest` drives a receiver double that recomputes
  the HMAC independently.
- Webhook retry and SSRF guard (T2.4.2, #220): `core.webhook.WebhookTargetGuard`
  rejects non-http(s), malformed, unresolvable and hostless targets and any
  target whose resolved addresses are loopback, unspecified, private or
  site-local, link-local, multicast, documentation/reserved/benchmarking
  (`192.0.0.0/24`, `192.0.2.0/24`, `198.18.0.0/15`, `198.51.100.0/24`,
  `192.88.99.0/24`, `203.0.113.0/24`), CGNAT (`100.64/10`), IPv6 unique-local
  (`fc00::/7`), link/site-local, multicast, documentation/NAT64/discard/6to4
  (`2001:db8::/32`, `64:ff9b::/96`, `100::/64`, `2002::/16`), Teredo
  (`2001::/32`) or IPv4-mapped/compatible/translated with a forbidden
  address; every resolved address is checked. `resolveAllowed` returns an
  `AllowedTarget` resolved once, and `WebhookPoster` connects sockets directly
  to that pinned address (with Host/SNI/hostname verification for HTTPS),
  reading only the response status so redirects are never followed.
  `core.webhook.WebhookRetryPolicy` defaults to
  4 total attempts with exponential backoff 1 s, 2 s, 4 s capped at 30 s and
  retries only 429, 5xx and network `IOException`. `WebhookTransport` is the
  POST port implemented by `WebhookPoster`. `core.webhook.WebhookDelivery`
  wraps a transport, guard, policy and sleeper: it resolves/checks the target
  once before the attempt loop, returns the last result after the cap, rethrows
  the last network failure, and restores the interrupt flag when the backoff
  wait is interrupted. `WebhookNotifier` subscribes to the committed event
  publisher beside `EventHub`, looks up a per-service `WebhookSubscription
  {service, url, secret}` (in memory via `RouterHandler.webhooks()`), and
  enqueues delivery on a bounded daemon worker pool (4 workers, 64 queued
  tasks, drop on overflow) so a slow receiver cannot block flips/handovers,
  logs delivery failures without breaking the flip. Tests
  `WebhookTargetGuardTest`, `WebhookRetryPolicyTest`, `WebhookRetryTest`,
  `WebhookRedirectTest`, `WebhookNotifierSlowTest` and `AgentWiringTest`;
  decision 0059/0079/0080.
- Agent command channel (T2.3.1): `core.agent.AgentCommandChannel` tracks
  pending commands (`AgentCommand {commandId, service, type, deadline}`,
  `CommandAck {commandId, service}`) bound to their target gadget and socket:
  `connect` registers a sink, `order` sends the command frame, `acknowledge`
  clears it only on matching commandId, service, sending gadget and arrival
  before the deadline (ACKs from another gadget or at/after the deadline are
  ignored), and `escalateOverdue(now)` fails closed by withdrawing the service
  endpoint (`SqliteEndpointDao.withdrawByService`). An offline agent or failed
  send escalates immediately. `AgentEndpoint /_agent` resolves the bearer
  token through `TokenGadgetLookup` (`gadgets.token_hash`), closes unknown
  gadgets with 1008, registers the socket as the gadget's command sink, and
  dispatches protocol frames through `AgentSession`. `AgentService` issues
  `rotate-now`/`teardown`/`revoke` from handover, supervisor stop and gadget
  revocation paths (15 s deadline, only to connected owners); a supervised
  failover handover sends the `supervise` order from the admitted manifest
  strategy before falling back to teardown, and `RouterHandler.tick` sweeps
  overdue commands and expired leases.
  `scripts/verify-command-channel.sh` runs a fake agent that ACKs
  `rotate-now` (endpoint kept) and ignores `teardown` (endpoint withdrawn).
- Supervised mode (T3.2.5): `CommandType.SUPERVISE` sends an ordered concrete
  `providers` list plus `deadline` over /_agent; `SupervisedMode` sends the
  selector's viable order (audited `select-provider`), the stub
  `SupervisedExecutor` walks the order before the deadline and fails over on a
  launch failure, an ACK clears pending, and an ignored order escalates at the
  deadline by withdrawing the service endpoint. Decision 0107.
- Handover state machine (T2.3.2): `core.handover.HandoverStateMachine` is a
  pure, I/O-free state machine for one endpoint handover defined by
  `HandoverStart` (handover id, service, old/new generation, reason,
  handoverMode, startedAt, ackDeadline, drainGraceMillis, starting
  subscribers). The required set is the start snapshot of connected
  ACK-capable subscribers; offline and pull-only subscribers are excluded,
  and mid-handover `subscriberJoined` joiners are never added. `acknowledge`
  records applied ACKs with `activeSessionsOnOld` (`RECORDED`, `DUPLICATE`,
  `NOT_REQUIRED`, `RETIRED`). States are `AWAITING_ACKS` -> `DRAINING` (all
  required ACKed) -> `RETIRED` at `min(lastAck + drainGrace, ackDeadline)`,
  or directly at `ackDeadline` with missing subscribers reported;
  `LEAK`/`REVOKE` starts retired immediately. The service route's
  `HandoverMode` selects the policy: `ACK_BARRIER` as above;
  `OVERLAP_TIMER` dual-serves until `ackDeadline` and retires then
  regardless of ACKs; `IMMEDIATE` retires at `startedAt`. Time is passed to
  every call.
- Handover wiring (T2.3.3): `core.handover.HandoverCoordinator` starts a
  handover from a `HandoverRequest` (service, replacement endpoint, reason,
  mode, ackDeadline, drainGraceMillis): it snapshots the service's
  connected subscribers from `EventHub` (`subscribersFor`, with each
  subscription's id and kind), flips the registry to the replacement at
  generation + 1 with the old endpoint as `fallback`, and publishes the
  committed `endpoint.changed` event with `handoverId`, `reason`,
  `ackRequired` (true only when retirement waits for the ACK barrier) and
  `ackDeadline` (`EndpointEvent` carries an optional `HandoverNotice`;
  replay keeps the endpoint change only). `EventsEndpoint` registers its
  socket as `ACK_CAPABLE` in the hub, accepts `endpoint.ack`
  `{handoverId, service, activeSessionsOnOld}` text frames after subscribe
  (`EndpointAck`), and routes them to `HandoverCoordinator.acknowledge` with
  the subscription id; SSE streams register `PULL_ONLY` and never block.
  Retirement clears the old endpoint `fallback` on the fenced new
  generation (`SqliteEndpointDao.clearFallback`) and publishes
  `endpoint.retired` for the old generation with `missingSubscribers` when
  any. `acknowledge` retires when the machine is ready; `sweep(now)` retires
  handovers whose drain grace or deadline arrived. `RouterHandler` owns the
  coordinator, shares it with `EventsEndpoint`, and exposes `handovers()`
  for the rotation loop; decision 0103.
  `scripts/verify-handover.sh` drives two subscribers ACKing and a
  missing-ACKer deadline against a fixture server.
- Tunnel provider SPI (T3.1.0): `core.tunnel.TunnelProviderPlugin` is the
  plugin SPI (`id`, `capabilities`, `start(int localPort) -> TunnelEndpoint`,
  `health`, `stop`). `TunnelEndpoint` carries provider, address and optional
  expiresAt. `TunnelCapabilities` records protocols (http/tcp/udp), address
  shape (publicUrl/host:port), optional lifetime, expiryKnown, interstitial,
  auth modes, runner requirement (embedded/binary/ssh) and quota notes.
  `TunnelProviderRegistry` resolves plugins by concrete `TunnelProvider` id
  (never `auto`), rejects duplicates and renders a markdown capability table
  (`CapabilityTable`) from the descriptors; runners #60-#63 implement the SPI.
- Through-tunnel health check (T3.2.2): `core.tunnel.TunnelHealthProbe` /
  `HealthProbeTunnelProbe` verifies a started tunnel endpoint end-to-end
  before `TunnelSupervisor` flips it into the directory; production selects
  the `HealthProbe` SPI strategy by endpoint scheme (http/https status < 500,
  tcp connect; 5 s timeout, 5 attempts, 2 s delay). Unhealthy endpoints stop
  the plugin and throw `TunnelUnhealthyException` without replacing the
  existing primary. `RouterHandler` accepts an injected probe for tests and
  defaults to the SPI probe; decisions 0068, 0118.
- Phone-managed services and supervisor (T3.1.6): `core.tunnel.ManagedService`
  `{service, localPort, strategy}` persists via `SqliteManagedServiceDao`
  (`managed_services` table, `RegistryDatabase` v7). `core.admin.AdminServices`
  serves `/_admin/services` CRUD: `POST` creates config, selects a provider
  via `ProviderSelector`, starts the plugin and flips a supervised endpoint
  (gadget `phone`, owner `supervised`, generation +1, plugin expiry or 24 h
  fallback, plugin health); failures roll back config / withdraw endpoint and
  return 502, duplicate config is 409. `PUT` restarts on change (and restores
  old config on failure); `DELETE` removes config, stops tunnel and
  withdraws endpoint. `RouterHandler` exposes `tunnels()` and takes an
  optional plugin registry; `RouterService` registers `CloudflaredRunner`
  and stops all managed tunnels on shutdown. Decision 0067;
  `scripts/verify-supervisor.sh` drives POST config -> live cloudflared
  tunnel -> `/_resolve` -> fetch through the endpoint -> DELETE 204 -> 404.
- Supervised tunnel rotation (T3.2.3): `core.tunnel.TunnelRotationLoop`
  ticks handovers and rotates due managed tunnels using
  `ProviderLifetimeTable.acquireAt` (`ProviderLifetimeTable.lifetime` /
  tunnel-reported expiry, no fixed lifetime means no automatic rotation).
  `TunnelProviderRegistry.registerFactory` supplies fresh plugin instances
  so `TunnelSupervisor.acquireReplacement` can start and health-check a
  replacement while the old tunnel still serves. The flip goes through
  `HandoverCoordinator.start` with the old endpoint as `fallback` and
  reason `rotation`; retirement stops the old plugin via the coordinator's
  retirement listener and clears the fallback. Failed replacement stops the
  replacement and keeps the old primary. `RouterHandler` exposes
  `rotation()`; `RouterService` ticks it every second. Decision 0070;
  `scripts/verify-rotation.sh` forces a 5-second lifetime and asserts zero
  failed resolves/fetches through acquire -> dual-serve -> flip -> handover
  -> retire (decision 0129).
- Failover (T3.2.4): `TunnelSupervisor.start` tries each viable provider in
  order on spawn failure or an unhealthy endpoint; `failover(service)` /
  `failoverUnhealthy()` skip the dead provider, stop the service's running
  and retiring plugins, start the next viable one and flip a new endpoint
  under the same stable service name with the next generation (withdrawing
  it when no replacement starts). `RouterService` starts the 1 s health
  monitor and stops it on shutdown; decision 0073.
- Network-change reconnect (#104, decision 0122): `core.tunnel.NetworkChangeReconnect`
  detects debounced interface-set diffs from the #76 enumerator and retries
  failed reconnect actions with capped exponential backoff+jitter (1 s→30 s,
  0.5, `ReconnectBackoff`). `RouterHandler.networkReconnect` re-probes/restarts
  only unhealthy managed tunnels (`TunnelSupervisor.reprobeAndRestartUnhealthy`,
  pending retries until success or explicit stop) and closes live `/_agent`
  sockets via `AgentService.requestControlPlaneReconnect` so Go agents reconnect
  and re-register; `RouterService` ticks the loop on its existing 1 s thread and
  closes it on shutdown.
- Candidate publication (T4.1.2): `core.shortcut.EndpointCandidatePublisher`
  bridges `CandidatePublisher` to `SqliteEndpointDao`: `sync(service, port,
  now)` refreshes sources and writes the merged ranked local candidates into the
  endpoint record, `withdraw(service, now)` removes them, and `sweep(now)` drops
  expired candidates from every endpoint. `SqliteEndpointDao.updateCandidates`
  updates only `candidates` under a service+generation fence without advancing
  the generation, records a `candidates.changed` event in `event_log` when the
  list changes, and publishes it after commit through the shared `EventHub`.
  Candidates from other sources (agent registrations, `tunnel`,
  `proxy-fallback`) stay; authorized `/_resolve` returns local candidates,
  unauthorized callers do not. Production caller: `CandidatePublicationLoop`
  ticks in `RouterService`'s existing 1 s rotation thread (sweep every tick,
  sync every 5 s for running managed services and phone-local route upstreams,
  withdraw via `TunnelSupervisor` stop listeners); sources come from
  `ShortcutCandidateSources.system(InterfaceEnumerator)` (interface + USB over
  the #76 enumeration). Decision 0078; `scripts/verify-candidates.sh` toggles a
  fake hotspot and shows resolve before/after plus the events;
  `CandidatePublicationWiringTest` proves the tick wiring.
- LAN forwarder (T4.2.1): `core.shortcut.LanForwarder` binds TCP listeners on
  enumerated hotspot/Wi-Fi/USB private addresses (never wildcard, cellular or
  public) and relays to loopback upstreams for active loopback routes and
  running managed services whose `shortcutMode` allows local exposure via
  `ShortcutForwardTargets`; non-loopback upstreams are refused by
  `LoopbackUpstream.parse`. Bounded worker pool, idle timeout, fail-closed
  binds, transition logs via `ForwarderLog`. `RouterHandler` builds it
  (`localForwarder`), `RouterService` ticks it on the 1 s rotation thread and
  closes it on shutdown. Decision 0110; `scripts/verify-lan-forwarder.sh`.
  `shortcutMode` is enforced on the next tick across tunnel start/stop,
  resolve, redirect, forwarding, LAN directory and mDNS (decision 0084).
- LAN directory (T4.2.2, #81): `core.shortcut.LanDirectoryServer` serves the
  same directory handler on up hotspot/Wi-Fi/USB private addresses only
  (`InterfaceEnumerator` + `BindAddressPolicy`), one `HttpServer` per
  address on the directory port, reconciled on the 1 s tick and closed when
  the interface goes down or on shutdown; never wildcard, cellular or public,
  bind failures retry without wildcard fallback, enumeration failure closes
  all LAN listeners. Auth rules are unchanged because loopback and LAN share
  one `TokenAuth`/`LoginPage`/`BrowserAuth`/`RouterHandler` chain and session
  store/throttle. Plain HTTP on LAN is sniffable: session cookies are always
  `Secure` (browsers fail closed over plain LAN HTTP) while bearer tokens
  remain unchanged and the local network is documented as trusted for public
  reads only. `RouterHandler.lanDirectory` wraps the chain in
  `LanShortcutModeGuard` so `never` routes are hidden from LAN
  `/_resolve/<service>`, `/<service>` and the `/_admin/routes` listing while
  loopback management still lists all routes. Decision 0081;
  `scripts/verify-lan-directory.sh` curls `/_health`, 401 admin and 404
  unknown path via the hotspot IP, checks public refusal, and shows the port
  closed after hotspot off.
- mDNS advertisement (T4.2.3, #82): `core.shortcut.ServiceAdvertisement`
  defines `_phone-router._tcp` records for the directory (`phone-router`,
  directory port, TXT `role=directory`) and forwarded shortcut services
  (`phone-router-<service>`, service port, TXT `role=service` + `service`) with
  no token/candidate/upstream TXT keys. `MdnsAdvertisementLoop` reconciles them
  on the 1 s tick only while private hotspot/Wi-Fi/USB addresses are up, retries
  async registration failures fail-closed, unregisters stale late successes,
  re-registers on network address changes and withdraws on down/close;
  `MdnsAdvertisementRegistrar` is the thin `NsdManager` adapter, `RouterService`
  ticks and closes it, decision 0082; `scripts/verify-mdns.sh` (laptop check
  `avahi-browse -rt _phone-router._tcp`).
- Control-plane transports (#197, decision 0089):
  `core.controlplane.ControlPlaneTransport` SPI with kinds `ngrok`,
  `cloudflare-quick`, `tailscale-serve`, `direct-lan`, capability descriptor
  (reachability, stable address, account, DNS TXT pointer), status
  `{health, detail}`, registry and capability table. `BuiltInControlPlaneTransports`
  wraps the existing ngrok external-agent path, `CloudflaredRunner` and
  `TailscaleServeRunner` health plus `LanDirectoryServer` listener status
  without starting any process or moving the dev domain;
  `ControlPlaneTransportStrategy` defaults to `ngrok -> cloudflare-quick ->
  tailscale-serve -> direct-lan` and `ControlPlaneTransportSelector` falls back
  fail-closed. `GET /_admin/control-plane` reports strategy, selection reason
  and per-transport health; `RouterService` wires live LAN status through
  `RouterHandler`. Activation/failover stays staged for Epic 7; default
  behavior is unchanged. Details in [tunnels](tunnels.md).
- Event transports (#196, decision 0114): `core.events.EventTransport` SPI
  with kinds `wss`, `sse`, `webhook`, `pull`, capability descriptor
  (`push`, `deliveryReceipts`, `ackCapable`, description), registry and
  capability table; `BuiltInEventTransports.registry()` wraps the existing
  transports unchanged, `EventTransportStrategy` defines the default fallback
  `wss -> sse -> webhook -> pull`, and `EventTransportSelector` picks the first
  viable transport. Optional per-subscription `transports` config on `/_events`
  and `/_events/sse` is restricted to the connected transport; `RouterService`
  wires the registry through `RouterHandler`. Details in
  [protocol](protocol.md).
- Alert channels (#199, decision 0092): `core.alert.AlertChannel` SPI with
  kinds `android-notification`, `webhook`, `email`, `ntfy`, `log-only`,
  capability descriptor `{available, description}`, `AlertChannelRegistry`
  and markdown capability table. `AlertEvent {type, service, occurredAt,
  reason}` carries `rotation` (info), `failure` (warning) or `leak`
  (critical); reason/service are validated safe codes so payloads never
  include raw exception text, secrets or private addresses (#85).
  `AlertStrategy` routes each severity through an ordered channel chain
  (default `android-notification -> webhook -> log-only`) plus same-event
  dedupe and per-service rate-limit windows; `AlertChannelSelector` skips
  unavailable/rejecting channels fail-closed and `AlertService` enforces the
  limits synchronously then delivers asynchronously on a bounded pool with
  channel fallback (`fire` returns `AlertFireResult`). Built-ins:
  `LogOnlyAlertChannel` (always available), `WebhookAlertChannel` (optional
  `AlertWebhookTarget`, reuses `WebhookDelivery` SSRF guard/HMAC and fails
  closed when unconfigured or non-2xx), `AndroidNotificationAlertChannel`
  (thin `AlertNotificationSink` port wired by `AndroidAlertNotifier` /
  `NotificationManager`, channel `phone_router_alerts`), and fail-closed
  unavailable stubs `EmailAlertChannel`/`NtfyAlertChannel`.
  `RouterHandler` installs the registry/strategy/service and exposes
  `alerts()`/`alertChannels()`/`alertStrategy()`, `RouterService` wires the
  Android sink and closes alerts on stop; handover start listeners emit
  rotation/leak/failover alerts and supervisor/rotation failure listeners
  emit failure alerts with safe codes. Tests `AlertChannelTest`,
  `AlertWebhookChannelTest`, `AlertWiringTest`.
- Health probes (#194): `core.health.HealthProbe` SPI (kinds http, tcp,
  ssh-banner, websocket, process-alive, script) with a capability descriptor,
  `HealthProbeRegistry` and markdown capability table; typed `HealthTarget`
  records and `ProbeResult`. `HealthProbeStrategy {probes, mode}` plus
  `HealthProbeEvaluator` evaluate first-success or all-must-pass per
  service; built-in probes use a 2 s default timeout. Decision 0106;
  details in [health](health.md). Production tunnel checks are wired through
  `HealthProbeTunnelProbe` + `BuiltInHealthProbes.tunnelRegistry` +
  `TunnelHealthStrategies` (http/https -> http status < 500, tcp -> connect)
  in `TunnelSupervisor`/`RouterHandler` defaults, decision 0118; the legacy
  `HttpTunnelHealthProbe` remains tested compatibility code only.
- Epic 7 loopback smoke verifier (#107, decision 0123): `scripts/verify-smoke.sh`
  compiles `test/dev/mbanucu/phonerouter/core/SmokeVerify.java` (real routing,
  agent, event and handover wiring with a seeded gadget token, redirect route
  `/dummy` and loopback `/_verify/rotate` / `/_verify/state` triggers),
  `SqliteCliDatabase` and the Go agent, starts a loopback dummy HTTP service
  and a fake `cloudflared`, and runs `scripts/verify-smoke.py`. The driver
  asserts the Go agent registers generation 1, `/_resolve/dummy` returns the
  endpoint, the `/dummy/hello?x=1` redirect preserves deep paths, then stops
  the agent, starts `phone-router-agent daemon` and verifies its cache snapshot
  plus the fixture's subscriber count, forces a handover to the dummy URL
  through `HandoverCoordinator.start`, waits for the subscriber's
  `endpoint.ack`, checks old generation 1 retired with no missing subscribers
  and cleared fallback/cache fallback, then re-resolves and follows the
  post-rotation redirect to `smoke-dummy-ok`. Stages print `PASS stage=...`;
  a broken stage prints `FAIL verify-smoke: <stage>: <reason>` and exits 1.
  CI's `verify` job runs it with the deterministic verifiers; no ngrok,
  public tunnel or domain move is involved.
- Epic 10 publish-resolve-connect smoke verifier (#341, decision 0162):
  `scripts/verify-publish-resolve-connect.sh` compiles the Java
  `PublishResolveConnectVerify` fixture (real publish, agent on-demand lease
  and resolution wiring, SQLite gadget token hash, and a loopback-origin
  rewrite of the fake tunnel endpoint) and Go agent, then runs
  `scripts/verify-publish-resolve-connect.py`. The driver starts the fixture,
  a loopback origin, a publisher agent with registrar DNS/API and a fake
  `cloudflared`, the resolver local DNS mode and the local-proxy. Stages
  assert registrar DNS interception and unrelated REFUSED, `POST
  /api/register` declaration `site.dir`, resolver DNS `site.dir -> 127.0.0.1`
  through the on-demand `lease.request`/`lease.response` path without a
  stored endpoint lease, local-proxy HTTP `Host: site.dir` forwarding to the
  origin, registrar delete 404, and publisher shutdown stopping the fake
  tunnel process tree. Stages print `PASS stage=...`; a broken stage prints
  `FAIL verify-publish-resolve-connect: <stage>: <reason>` and exits 1. CI's
  `verify` local shard runs it with the deterministic verifiers; no ngrok or
  public endpoint is involved.
- Private address visibility (#85, decision 0083): `core.registry.AddressPrivacy`
  classifies loopback/RFC1918/CGNAT/link-local/ULA/multicast/unspecified,
  IPv4-mapped private, localhost/`.local`/single-label hosts and malformed
  numeric literals fail-closed; candidate filtering checks both `CandidateKind`
  and address host. `core.auth.TokenEndpointAuthorizer` grants the full local
  view only to the directory bearer, the endpoint's owning gadget bearer, or a
  valid browser session cookie; `RouterHandler` shares the production
  `SessionStore` with `RouterService` so sessions authorize private redirects.
  `ResolutionRoutes`/`RedirectRoutes` redact candidates and fallback addresses
  and return 404 for unauthorized private endpoints; `/_events` and
  `/_events/sse` keep the full view only for the ACL-authorized owning gadget
  (anonymous/directory/other gadgets refused before data); webhook payloads use
  `EndpointEvent.publicJson()` and skip private-endpoint events; admin APIs
  stay directory-bearer only with full export. Login/error/gadget JSON bodies
  carry no private addresses or token hashes. mDNS TXT (`ServiceAdvertisement`)
  carries only `role`/`service` attributes (no addresses, tokens or upstreams),
  and mDNS hostnames flow as LAN candidates through the same filter.
- Agent protocol (Epic 2), tunnel pool (Epic 3), shortcuts (Epic 4),
  Go agent/resolver (Epic 5), admin UI/hardening (Epic 6),
  migration (Epic 7, Michael's go-ahead per step).
