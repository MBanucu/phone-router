# State checkpoint

Updated: 2026-12-20. Update at every milestone boundary.

## Done
- Epics 1-5 complete: Epic 1 (#1), Epic 2 (#35), Epic 3 (#57), Epic 4
  (#74) and Epic 5 (#86) plus their milestones and tasks are closed.
- Epic 1 — directory core (Android app): plain Java 17 app, foreground
  `RouterService`, in-repo HTTP/1.1 + WebSocket + SSE server, SQLite registry
  v7 with route/endpoint/gadget/audit/managed-service/event tables, directory
  token provisioning with hashed-at-rest tokens, browser login/session,
  rate limiting and failed-auth throttling, `/_resolve`, redirects/deep paths,
  audit log/export/import, release/debug APK variants, coverage gate/trend
  and protected-main quality gates (format, architecture, test-presence).
- Epic 2 — agent protocol, events, handover and webhooks: `/_agent` WSS
  upgrade with per-gadget bearer auth, manifest admission + lease,
  registration, heartbeat/lease expiry, reconnect reconciliation; `/_events`
  subscribe/snapshot/replay/push plus ticketed SSE; command channel with
  deadline ACKs; handover state machine/coordinator and per-service modes;
  HMAC webhook POST with retry cap, backoff and SSRF guard.
- Epic 3 — tunnel pool and supervision: provider plugin SPI and
  protocol-aware registry, built-in runners (Cloudflare Quick/cloudflared,
  Pinggy HTTP/TCP, localhost.run, Serveo, Tailscale serve HTTP/TCP, zrok;
  #61 repurposed after bore.pub DNS was verified dead), managed-service
  CRUD/supervisor, provider selection and lifetime table, through-tunnel
  health check, rotation loop with failback/backoff safety, supervised mode
  and failover; ngrok-java spike evidence (#72) and external ngrok agent path
  (#73) decisions recorded.
- Epic 4 — local shortcuts: `CandidateSource` SPI + publisher, interface
  enumeration, agent-registered candidates, LAN forwarder, LAN directory on
  hotspot/Wi-Fi/USB private addresses, mDNS advertisement, `shortcutMode`
  enforcement across all surfaces, and private-address visibility filtering.
- Epic 5 — Go agent and resolver helpers: Go module/CLI skeleton (#88,
  PR #237), WSS client (#89, PR #239), tunnel spawn/registration (#90,
  PR #242), heartbeat/rotation/supervised orders (#91, PR #245),
  phone-unreachable serving/offline rotation/reconnect (#92, PR #247),
  subscriber daemon/cache/handover ACK (#96, PR #244), `resolve` CLI (#94,
  PR #238), candidate probing/cache (#95, PR #240), and `ssh-proxy`
  ProxyCommand with pinned host-key docs (#97, PR #246).
- Cross-cutting/hardening: bounded HTTP workers/limits, server hardening
  (#220, PR #232), resolution safety (#219), auth wiring (#216), fail-closed
  CI gates and deterministic verifiers (#221, PR #233), coverage
  measurement/gate/trend (#165/#189/#192), AuthProvider SPI (#198, PR #248,
  decision 0091), ControlPlaneTransport SPI (#197, PR #243, decision 0089),
  EventTransport SPI (#196, PR #241, decision 0114), HealthProbe SPI
  (#194/PR #208, decision 0106) wired into production tunnel checks via
  `HealthProbeTunnelProbe` (#254, decision 0118),
  service list UI (#99, PR #249, decision 0117) and parallel worktree
  driving.
- Wiki lint adoption (#173): `scripts/wiki_lint.py` fails closed on broken
  links, orphan wiki pages, invalid state checkpoint structure/stale Done
  markers, invalid/unindexed decision records, duplicate decision numbers
  and missing decision references; CI `wiki` job runs it alongside the
  log-index check; `llm-wiki` skill carries the epic-boundary checklist.
- Epic 13 phone SSH directory name and trust model (#395, PR #427, decision
  0177): defines the stable `ssh.dir`/`ssh.<D>` directory name for the
  existing phone `sshd` on `127.0.0.1:8022`, one-year registrar/`/_publish`
  publisher registration, a Go agent `ssh.dir` Pinggy TCP service,
  generation-fenced TCP lease and `ssh-proxy` probe/fallback rules, the
  mandatory out-of-band ed25519 host-key pin
  (`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`), strict key-only
  auth, make-before-break rotation, fail-closed boundaries, app graph
  visibility and the rule that the existing phone `sshd` is never restarted
  or reconfigured; adds use case 8 with four SVG diagrams and updates
  ssh/use-cases/architecture docs.

## In flight
- #400 Epic 13 live verification of SSH through the directory network (this
  branch, decision 0183): adds deterministic loopback verifier
  `scripts/verify-ssh-directory.sh` + Python driver + Java
  `SshDirectoryVerify` fixture in the CI local shard; publishes `ssh.dir`
  through the virtual registrar and `/_publish`, admits `ssh.dir` and legacy
  `ssh-termux` on the real Java directory fixture and Go agent, registers
  generation 1 `tcp://` Pinggy leases, maps fake tunnel endpoints to
  driver-owned loopback forwarders and returns the mapped endpoint with no
  direct candidates so `ssh-proxy` uses the endpoint lease path, pins a
  throwaway temporary `sshd` host key
  (random port, never port 8022 or the real phone sshd), proves strict
  OpenSSH wrong-pin failure, triggers `rotate-now` so generation 2 moves new
  connections while a generation 1 session drains, checks legacy `ssh-termux`
  resolve/connect, missing-name exit 3 and token redaction, and compares the
  throwaway sshd PID/config/host-key hashes before and after; TCP echo
  fallback with explicit notes when OpenSSH binaries are absent; never
  restarts or reconfigures the existing phone `sshd`.
- #413 Epic 14 live QUIC verification with demo.dir (this branch,
  decision 0184): adds `scripts/verify-quic-live.sh` running
  `TestQuicLiveVerifyDemoDir` in `agent/quicpublisher` (local cert, loopback
  UDP publisher, QUIC v1/TLS 1.3 client, PRQ1 PROBE/DATA relay, fail-closed
  unknown service, TLS 1.3 check), wired into CI `verify (local)` and
  `ci_wiring_check.py`; updates docs/wiki/agent/scripts contracts; no
  production behavior or live phone changes.
- #410 local-proxy QUIC default with TCP fallback (this branch, PR #439):
  adds the `agent/quicclient` client package (with pure unit tests for
  mode/candidate helpers) and makes `agent/localproxy` QUIC the default
  transport with TCP fallback: `Config.QuicMode` (`auto` default, `off`,
  `require`) with fail-closed validation, `QuicProbeTimeout`/
  `QuicDialTimeout`/`QuicIdleTimeout`, a `quicclient.Client` built unless
  the mode is `off`, `resolveTarget` returning the lookup once for shared
  target parsing and QUIC candidate detection, `forwardHTTP`/`forwardTLS`
  trying each QUIC candidate via the client `ForwardAddress` (prefix-replay
  wrapper) and falling back to TCP only in `auto`, `require` never falling
  back, egress proxy keeping QUIC skipped and `require` failing closed,
  plus `agent/localproxy/quic_fallback_test.go` (TCP fallback on QUIC dial
  failure, mode off ignoring QUIC, require failing without QUIC, no QUIC
  candidates using TCP).
- #407 Epic 14 Go QUIC dependency and build integration (this branch,
  decision 0168): pins `github.com/quic-go/quic-go v0.54.1` in `agent/go.mod`
  for the Go 1.23 module and keeps `CGO_ENABLED=0` linux amd64/arm64 builds;
  adds `agent/quicstream` with the bounded PRQ1 DATA/PROBE header codec
  (lowercase directory name, 262-byte maximum, fail-closed) and one-byte
  PROBE status codec, and `agent/quictransport` with ALPN
  `phone-router-quic/1`, QUIC v1 only, idle timeout 5..300 s (default 30 s),
  64 bidirectional streams max and 0-RTT, datagrams and unidirectional
  streams disabled; adds `scripts/verify-quic-build.sh` to the CI local
  shard; Go tests cover header, status, config bounds and a loopback QUIC v1
  PROBE round trip; no live behavior changes, #408-#413 remain.
- #398 host-key pinning and rotation handling (this branch, decision 0180):
  adds `agent/sshhostkey` and `phone-router-agent ssh-hostkey
  pin|verify|stage-rotation|retire-old` for strict mode 0600
  `HostKeyAlias phone-router-ssh` known_hosts pin files with a required
  trusted-channel SHA256 fingerprint, rejection of private-key material,
  unknown or changed keys, loose modes and TOFU, atomic overlapping rotation
  stage and old-pin retirement; adds CLI wiring and Go tests,
  `scripts/verify-ssh-hostkey.sh` with throwaway temporary sshd OpenSSH
  checks in the CI local shard, decision and docs; never restarts or
  reconfigures the existing phone `sshd`.
- #399 Epic 13 app UI and block diagram visibility for the phone SSH service
  (this branch, decision 0182): adds Android-free `core.graph.PhoneSshService`
  public metadata (`ssh.dir`/`ssh.<D>` label rule, `127.0.0.1:8022` origin,
  pinned public host-key fingerprint), makes `NetworkGraphBuilder` show
  distinct service, publisher, lease, provider and `sshd` process blocks for
  the phone SSH service with `ssh`/`tcp` resolve, route, lease, tunnel and
  upstream arrows and public fingerprint detail attributes while legacy
  `ssh-termux` stays distinct, refreshes the graph feed after `/_publish`
  requests and expired published-name pruning, and shows the `sshd` address
  in the canvas process summary; tests `NetworkGraphBuilderTest`,
  `GraphDetailViewModelTest`, `GraphCanvasViewModelTest` and
  `RouterHandlerTest`; does not touch or restart `sshd`.
- #396 Epic 13 publisher registration for the phone SSH service (this branch,
  decision 0179): adds opt-in Go agent service field `publish: true` which
  requires the `registrar` block and a normalized lowercase directory hostname
  with a dot; config validation rejects missing registrar, uppercase or
  invalid names and single-label names, the registrar gains a redirect-free
  loopback `Client` for `POST /api/register` with the registrar Host header
  and API key, and the live agent self-declares each published service as
  `127.0.0.1:<localPort>` through the virtual registrar and `/_publish` with
  the one-year default TTL 31536000 before `/_agent` admission, failing
  closed without starting the session on invalid names, foreign ownership,
  stale generations, malformed responses or declaration errors; adds
  `config/ssh-publisher.json.example` with `ssh.dir` Pinggy TCP on-demand and
  legacy `ssh-termux`, Go config/registrar/CLI tests and Java
  `PublishEndpointTest` coverage; does not touch or restart `sshd`.
- #397 Resolver ssh-proxy client configuration (this branch, decisions 0177
  and 0181): `agent/sshproxy` adds `Target`/`TCPTargets`/`Resolver` so
  `ssh-proxy` resolves the full `ssh.dir`/`ssh.<D>` name fresh per connection,
  rejects expired lookups (exit 3) and stale repeated generations, keeps
  ranked direct TCP candidates plus a valid TCP endpoint lease, removes
  HTTP/HTTPS entries and deduplicates addresses, probes each target with a
  TCP connect and optional bounded SSH-2.0 banner read without sending client
  bytes, repeats failed probes up to three attempts in the 5 s budget, fails
  closed without HTTP or legacy fallback and does not leak the bearer token;
  `resolve.ParseTCPEndpoint` validates TCP endpoint/candidate addresses; adds
  the concrete `config/ssh_config.ssh-dir.example` and NixOS
  `services.phone-router-agent.sshClient` strict Host block with optional
  out-of-band mode 0600 `pinnedHostKey`; Go tests and
  `scripts/verify-ssh-proxy.sh` cover endpoint, expiry, banner, repeat and
  token-redaction behavior; existing phone `sshd` is never restarted or
  reconfigured; #400 remains.
- #391 graph design images and accessibility (this branch, decision 0178):
  adds Android-free `core.ui.GraphAccessibility` and `GraphAccessibleEntry`
  building screen-reader diagram descriptions, one entry per block and
  connection, and detail/link descriptions; `GraphDiagramView` sets the full
  diagram description, uses 24 dp tap slop and scaled font sizes;
  `GraphPanel` adds a clickable `Blocks and connections` list under the
  diagram; `GraphDetailPanel` groups info rows, names the back link and hides
  the decorative state dot; the legend is worded in full sentences; adds
  phone design screenshots `docs/design/ui-graph.png`,
  `ui-graph-bottom.png`, `ui-graph-detail.png` and
  `ui-graph-connection-detail.png`. Tests `GraphAccessibilityTest`,
  `GraphScreenWiringTest`, `GraphDetailWiringTest`.
- #390 app diagram live updates from directory events (this branch, decision
  0175, PR #426): adds Android-free `core.graph.DirectoryGraphFeed` and
  `NetworkGraph.hasSameContent` so the graph rebuilds on endpoint events and
  route mutations, notifies only on block/arrow changes ignoring
  `generatedAt`, fails closed to empty on build errors and delivers the
  stopped state once; `RouterHandler` refreshes the feed from its endpoint
  event publisher and route CRUD, `RouterService.observeDirectoryGraph`
  forwards updates to the app and stop detaches with empty, `MainActivity`
  subscribes while resumed and refreshes `GraphPanel` on the UI thread, and
  `GraphDiagramView` skips unchanged redraws; the 1 s tick snapshot stays the
  fallback for admin HTTP routes, published names, managed services, quota
  and presence; design/accessibility (#391) is implemented in the entry above.
- #387 app block diagram canvas with service blocks and #388 app diagram
  connection arrows with protocol and state (this branch, decisions 0176 and
  0173): adds the seventh `Graph` bottom-navigation destination with a
  `GraphPanel` hosting the `GraphCanvasView` `Canvas` view, the
  `GraphDiagramView` arrow diagram and tap detail pages; Android-free
  `core.ui.GraphCanvasViewModel`/`GraphCanvasModel`/`GraphBlock`/
  `GraphCanvasLayout`/`GraphCanvasBlockPlacement` group graph nodes by kind,
  map state/health to tones and compute non-overlapping columns, while
  `core.ui.GraphDiagramLayout`/`GraphDiagram`/`GraphBlockPlacement`/
  `GraphArrowPlacement`/`DiagramPoint`/`GraphStateTone` place blocks in kind
  bands and route each graph connection as an arrow with a
  `<protocol> · <state>` label, forward or bidirectional arrowheads and
  live/idle/failed/unknown tones; adds `AppStateSnapshot.graph()` with
  `AppStateStore.updateGraph`, `RouterHandler.networkGraph()`, `RouterService`
  tick refresh plus stop clear and `directoryGraph()` fail-closed empty; tests
  `GraphCanvasViewModelTest`, `GraphCanvasWiringTest`, `GraphDiagramLayoutTest`,
  `GraphScreenWiringTest` and updated state, handler, graph model, app screen
  and navigation shell tests; live updates (#390) are implemented above,
  detail pages (#389) below and design/accessibility (#391) above.
- #389 graph block and connection detail pages (this branch, decision 0174):
  adds `core.ui.GraphDetailViewModel`/`GraphDetailPage`/`GraphDetailNavigation`
  for service blocks and connection arrows with status, details, quota and
  tappable related links, `GraphDiagram.targetAt` block-before-arrow tap
  hit-testing, Android `GraphDetailPanel` with back link, state pill,
  sections and related-target taps, and diagram tap wiring in
  `GraphDiagramView`/`GraphPanel` that opens the panel, refreshes an open
  page and returns to the diagram on back or stale target; tests
  `GraphDetailViewModelTest`, `GraphDetailNavigationTest`,
  `GraphDiagramTargetTest`, `GraphDetailWiringTest`.
- #383 CA rotation and revocation for the directory trust bundle (this branch,
  decision 0171): `agent/localca` persists `ca-state.json` with active CA ids
  (`dir-local-ca-N`), an id counter and a permanent revoked fingerprint deny
  list; `Rotate()` creates an overlapping new CA and `Revoke(id)` removes a
  CA, denies its fingerprint and destroys its private key, with `TrustBundlePEM`
  returning all active CAs and `Issue` signing under the newest; `agent/trustbundle`
  adds a mode `0600` ES256 signing key and a `Publisher` that continues the
  generation and deny list from the previous bundle, self-verifies and writes
  atomically; CLI adds `ca rotate`, `ca revoke` and `trust sign`; Go tests,
  decision 0171 and wiki updated.
- #382 browser trust verification for https demo.dir (this branch, decision
  0185): Go `agent/trustbundle.VerifyBrowserTrust` and
  `phone-router-agent trust verify` verify a `.dir` HTTPS endpoint against
  the installed browser/system CA bundle (`--ca-file`, default
  `/etc/ssl/certs/ca-certificates.crt`) and optional verified trust state
  (`--state-dir`), failing closed on untrusted chains, missing or revoked
  CAs, expired state and non-active issuers; NixOS browsers use the system
  bundle paths wired by #381; docs and Go/CLI tests included.

- #406 Epic 14 QUIC data-plane design (this branch, decision 0168): defines
  the QUIC v1/TLS 1.3 data plane between resolver/local-proxy and publisher
  endpoint leases with an additive same-generation `quic://host[:port]`
  candidate, PRQ1 PROBE/DATA stream protocol, TCP fallback only before client
  bytes for transport failures, fail-closed TLS/trust/expiry/stale boundaries,
  rotation stream pinning, provider UDP capability and egress-proxy rules,
  config/NixOS semantics and use case 7 diagrams with service blocks and
  numbered arrows; docs and decision only, follow-ups #407-#413.
- #381 NixOS module trust-store installation for the directory trust bundle
  (this branch, decision 0169): Go `agent/trustbundle` verifies the signed
  trust bundle against `trust.bootstrapPins`, persists generation/expiry and
  a permanent revoked-CA deny list, atomically replaces the public active CA
  set and writes a combined system CA bundle fail-closed on expiry; the agent
  config gains non-secret `trust` settings and `phone-router-agent trust
  install`; the NixOS module exposes `trust` options, runs
  `phone-router-trust.service` and `.timer` every 5 minutes, and points the
  standard NixOS CA bundle paths at the verified mutable combined bundle;
  docs, decision 0169 and Go/config/CLI tests included.
- #386 directory network graph model and API (this branch, decision 0170):
  new Android-free `core.graph` model (block kinds `device`, `gadget`,
  `service`, `route`, `lease`, `provider`, `process`; arrow kinds `agent`,
  `resolve`, `route`, `lease`, `tunnel`, `upstream`, `publish`; state,
  direction, health, generation and quota), pure `NetworkGraphBuilder` over
  routes, endpoints, gadgets, published names, managed services, provider
  observations, agent presence and the ngrok quota, `DirectoryNetworkGraph`
  collector, read-only `GET /_admin/graph` endpoint dispatched by
  `RouterHandler` and guarded by the existing `/_admin` token auth, live
  ngrok quota wiring in `RouterService`, and `SqlitePublishedNameDao.findAll`.
  Adds wiki `graph.md`; the app canvas (#387) is in flight above (decision
  0176), and arrows (#388), detail pages (#389), live updates (#390) and
  design/accessibility (#391) are implemented in the entries above.
- #403 directory name expiration one year (this branch, decision 0167):
  Go publisher registrar default lease and declaration `ttlSeconds` are
  31536000 seconds (365 days), Java `PublishEndpoint` accepts `/_publish`
  `ttlSeconds` 1..31536000, and the registrar OpenAPI schema, guide, wiki and
  gadget-agent skill state the one-year default.
- #380 local-proxy TLS termination (this branch, decision 0172): adds
  optional `--tls-cert-dir DIR` (`localproxy.Config.TLSCertDir`) so the Go
  local-proxy terminates client TLS for configured `.dir` names with
  `<name>.cert.pem`/`<name>.key.pem` leaf files validated against the local CA
  `ca-cert.pem` (key mode 0600, validity, name, serverAuth, CA signature;
  missing/invalid files close before lookup or dial), requires decrypted HTTP
  `Host` to equal SNI, and forwards decrypted HTTP through the probed endpoint
  lease with per-service `upstreamHostMode` endpoint support; raw TLS
  passthrough stays the default when the flag is absent; tests cover local CA
  leaf serving, HTTPS endpoint Host mode, invalid leaves, Host mismatch,
  config validation and CLI wiring; browser verification (#382) remains a
  follow-up; the directory trust bundle endpoint is #378 above; NixOS trust
  install #381 (decision 0169) and CA rotation/revocation #383 (decision
  0171) are implemented.
- #378 Epic 11 directory trust bundle endpoint (this branch, decision 0165):
  adds `core.trust.TrustBundleEndpoint` serving the pre-signed bundle file
  from app-private `files/trust/bundle.json` at `GET|HEAD /_trust/bundle`
  without a bearer token (`application/json`, `Cache-Control: no-cache`,
  quoted SHA-256 `ETag`, `If-None-Match` 304), 405 for other methods, 404 for
  unconfigured/missing/unreadable/oversized/malformed/private-key-bearing
  bundles, strict public envelope validation without private-key material,
  wired into `RouterHandler` and `RouterService`; tests
  `TrustBundleEndpointTest`, `RouterHandlerTest`, `TrustBundleWiringTest`.
- #377 Epic 11 trust bundle design (this branch, decision 0165): defines the
  signed public trust bundle envelope/payload for `.dir` local CA
  certificates (strict JSON, unpadded base64url payload, `ES256` signature
  over a domain separator, monotonic generation, validity window, public CA
  PEMs, revoked CA fingerprints), directory `GET /_trust/bundle` served from
  app-private pre-signed storage without a bearer token, out-of-band
  `trust.bootstrapPins` SPKI SHA-256 pins with no trust-on-first-use,
  signing-key/CA/leaf rotation overlap, persistent CA revocation deny list
  and fail-closed refresh rules, with the private CA key never distributed by
  the directory. Adds wiki `trust-bundle.md` and updates
  architecture/resolver/use-cases/state; docs and decision only, follow-ups
  #378-#383.
- #379 local CA issuance for .dir certificates (this branch, decision 0166):
  `agent/localca` creates a local P-256 CA and issues `.dir` leaf server
  certificates with mode 0600 private keys and a public-only trust bundle;
  `phone-router-agent ca bundle|issue` prints only the CA certificate or
  file paths; tests and wiki updated; the directory trust-bundle endpoint
  is #378 above; NixOS trust installation (#381) and rotation/revocation
  (#383) are implemented; TLS termination (#380) and browser trust (#382, decision
  0185) remain separate (this branch).
- #354 eval/egress-proxy (stacked split PRs; decisions 0163/0164): adds use
  case 6 in `docs/use-cases/06-egress-proxy` (README + per-step SVGs;
  repackaging stays use case 5) and the shared opt-in `agent/egressproxy`
  HTTP CONNECT dialer wired into resolver lease probes, local-proxy forwarding
  and resolver DoH. Decisions 0163/0164 and use case 6 are the single source
  of truth (config precedence, `noProxy`, adaptive probing,
  `upstreamHostMode`, `demo`/`demo.dir` identity, DoH `upstream`), with one
  example `config/egress-proxy.json.example`; #363 deduped the wiki/CONTEXT/
  skill copies to links. Evaluation branch: do not merge to main without
  Michael.
- #340 repackaging and stream migration design (this branch, decision 0161):
  adds use case 5 in `docs/use-cases/05-repackaging-stream-migration` (four
  hand-written SVG steps) plus decision 0161: one Android app and one Go
  binary repackaged in place with additive config/schema, per-service
  dual-run publish/probe while legacy routes keep serving, new connections
  switch to the directory name while existing HTTP/HTTPS/WebSocket/SSE streams
  drain on their old lease/generation, raw TCP/SSH stays on legacy/`ssh-proxy`
  until a TCP proxy exists, legacy route/token remains rollback until verified
  drain; docs-only, no production behavior/live setup changed, certificate
  provisioning/TLS termination and #337/#338/#341 remain separate.
- #341 Epic 10 publish-resolve-connect E2E smoke (this branch, decision 0162):
  resolver local DNS and local-proxy now look up the full normalized
  directory name (`<service>.<suffix>`, e.g. `site.dir`) at
  `/_resolve/<directory-name>` while keeping the configured service label
  allowlist, fixing published-name resolution end to end. Added deterministic
  loopback verifier `scripts/verify-publish-resolve-connect.sh` + Python
  driver + Java `PublishResolveConnectVerify` fixture wired into CI `verify`
  local shard and `ci_wiring_check.py`: real directory RouterHandler/SQLite
  gadget hash, publisher virtual registrar DNS/API + on-demand fake
  cloudflared, resolver local DNS query through on-demand lease without
  stored endpoint, local-proxy HTTP Host forwarding to loopback origin,
  registrar delete 404 and tunnel process-tree stop on shutdown. Tests update
  resolver/localproxy/CLI expectations to full directory names and smoke
  stages; decision 0162, wiki resolver/architecture/protocol/use-cases/state.
- #339 TLS naming decision (this branch, decision 0158): chooses one
  operator-owned public DNS domain `D` as the naming namespace for both
  local-DNS names — directory names `<service>.<D>` and virtual registrar
  hostname `registrar.<D>` — with split-horizon DNS (no public A/AAAA), ACME
  DNS-01 wildcard certificates for `*.<D>` trusted by normal system roots, and
  resolver local-proxy client TLS termination for the directory name while
  verifying the endpoint hostname upstream; `.dir` and `domain-register.com`
  stay development placeholders. Docs/decision only: certificate provisioning,
  loading and TLS termination remain follow-up implementation work; current
  proxy raw passthrough (#330, decision 0151) is unchanged. Updated
  `docs/use-cases` naming model and READMEs plus wiki architecture/resolver/
  use-cases.
- #337 on-demand lease protocol messages (this branch, decision 0160): froze
  the `lease.request`/`lease.response`/`lease.error` `/_agent` JSON frames in
  `docs/on-demand-lease-protocol.schema.json` plus guide
  `docs/on-demand-lease-protocol.md` (exact fields, printable bounds,
  concrete provider allows, positive generation/deadline/expiry, examples,
  `x-limits`), wired shared production bound constants in Go `agent/client`
  and Java `LeaseWireValidation`/`OnDemandLeaseError`, and added Go
  `TestLeaseProtocolSchemaContractMatchesProduction`/live WebSocket
  lease-response test plus Java `OnDemandLeaseProtocolTest` (strict
  codecs/broker/live socket) and `OnDemandLeaseProtocolSchemaTest`.
- #331 lease setup/control owned by directory (this branch, decision 0157):
  Android-free `core.lease` adds `LeaseState`/`LeaseStateMachine`
  (`started -> registered -> published -> probing -> active -> draining ->
  retired`, fail-closed terminal retirement), `ProviderTemplate`/
  `LeaseProviderCatalog` (allowlisted Go-provider argv templates and
  lifetimes), and `LeaseController` wired into `AgentService`/`AgentSession`/
  `RouterHandler`/`RouterService`: manifest admission arms strict optional
  `providers`/`templates`/`directoryRotation` on the admission lease,
  registration validates ownership/generation/provider before flipping and
  drives lifecycle state, heartbeats update health/expiry, the 1 s tick sends
  one directory-owned `supervise` rotation per due lease, ACKs retire draining
  generations, and expiry/revocation/handover/shutdown retire fail-closed.
  Go agent parses armed fields strictly, validates templates against its local
  allowlist, executes them without a shell, uses armed providers and disables
  local deadline rotation when directory-owned while still sending heartbeats.
  Tests `LeaseStateMachineTest`, `LeaseProviderCatalogTest`,
  `LeaseControllerTest`, `AgentLeaseWiringTest`, `LeaseControlRouterTest`,
  `LeaseControlServiceWiringTest`, `JsonObjectTest`, Go
  `template_test.go`/`armed_lease_test.go`; TLS naming is decided in #339 above.
- #338 resolver endpoint probe + failure repeat (this branch, decision 0159):
  shared `resolve.LeaseResolver`/`ProbeEndpoint` validates lookups, probes the
  exact public endpoint lease (`HEAD` for http(s) without bearer or redirects,
  TCP connect for tcp/host:port), discards failed candidates and repeats the
  directory lookup up to 3 adaptive attempts within a 5 s budget (each may
  use remaining time, no positive probe cache; #354); wired into both
  resolver local DNS mode (caches/answers only probed leases; unexpired old
  generation kept while a replacement probe fails; all-failed SERVFAIL;
  404/revocation still NXDOMAIN) and local-proxy (probe before any client
  bytes, failed candidates never receive data, all-failed closes connection);
  Go unit/CLI wiring tests.
- #336 registrar API schema (this branch, decision 0155): froze the publisher
  registrar HTTP contract in `docs/registrar-api.openapi.json` plus guide
  `docs/registrar-api.md` (register/renew/delete requests, declarations,
  delete result, error shape, status/header/limits/DNS metadata) and added
  `TestRegistrarAPISchemaMatchesProduction` driving the live server and
  validating responses/examples against the schema; tightened request
  `Content-Type` to one exact `application/json` media type with optional
  `charset=utf-8` (`mime.ParseMediaType`), rejecting prefixes/duplicates as
  415.
- #332 on-demand endpoint lease (this branch, decision 0156):
  `GET /_resolve/<published-name>` with no unexpired stored endpoint asks the
  owning publisher over its live `/_agent` socket (`OnDemandLeaseBroker`,
  strict `lease.request`/`lease.response`/`lease.error`, 3 s bound),
  validates shortcut/privacy/expiry, audits `resolve` and relays the standard
  lookup JSON without persisting endpoints; Go agent optional service
  `onDemand` skips eager spawn/`register`, lazily reuses or spins up under the
  rotation lock bounded by deadline, and answers provider/endpoint/admission
  generation/expiry; failures retire the attempt fail-closed. Tests
  `OnDemandLeaseTest`, `OnDemandLeaseResolutionTest`,
  `OnDemandLeaseWiringTest`, Go config/client/CLI tests; legacy stored
  endpoints unchanged; directory-owned lease control is #331 above.
- #335 DNS wire codec (this branch, decision 0154): shared `agent/dnswire`
  parses/encodes bounded DNS queries, responses, error replies, upstream
  validation and TCP framing and is wired into both `agent/resolver` and
  `agent/registrar`, removing the duplicate resolver wire parser and
  hardening client/label/pointer/packet bounds; Go unit/wiring tests.
- #330 SNI/Host local proxy to endpoint lease (this branch): Go agent
  `agent/localproxy` + `phone-router-agent local-proxy --listen
  127.0.0.1:PORT [--suffix .dir]` routes loopback TLS SNI or HTTP Host
  directory names (configured services only) through `/_resolve/<service>` to
  the current endpoint lease, with fail-closed sniff/expiry/validation,
  bounded timeouts/connections and cancellation shutdown; decision 0151.
- #329 resolver agent mode + local DNS server (this branch): new
  `phone-router-agent resolver` mode and `agent/resolver` package with
  loopback-only UDP DNS for configured `<service>.<suffix>` (A/AAAA to
  configured answer IP default `127.0.0.1`), generation/expiry-fenced
  `/_resolve` lookup cache with singleflight and unexpired stale fallback,
  upstream forwarding, fail-closed malformed/expired/revoked handling, config
  `resolver` block and example; decision 0152, wiki `resolver.md`; local proxy
  (#330, decision 0151) is separate; on-demand lease spin-up is #332 above,
  directory-owned lease control is #331 above, and TLS naming is decided in
  #339 above.
- #328 publisher virtual registrar interception (this branch, decision 0153):
  optional Go agent `registrar` config (`hostname`, loopback `dnsListen`/
  `apiListen`, `apiKeyFile`/`PHONE_ROUTER_REGISTRAR_API_KEY` redacted in
  `--print-config`) wires `agent/registrar` into the live CLI: DNS UDP/TCP
  intercepts only the registrar hostname to `127.0.0.1` (AAAA NODATA, other
  REFUSED, malformed FORMERR), HTTP `POST /api/register|renew|delete` with
  bearer API key/Host check/auth throttle/strict 4 KiB JSON maintains per-name
  generations and 15 min leases (renew heartbeat, expiry withdrawal) and calls
  gadget-bearer directory `/_publish` via bounded redirect-free
  `HTTPDeclarer`; directory adds SQLite `published_names` (`RegistryDatabase`
  v8, `PublishedName`/`SqlitePublishedNameDao`, ownership/generation fences,
  tick expiry) and `core.publish.PublishEndpoint` wired in `RouterHandler`
  storing `name -> origin:host` with no endpoint lease. Tests Go
  config/registrar/CLI wiring + Java DAO/endpoint/RouterHandler; on-demand
  lease spin-up is #332 above and lease control #331 above.
- #333 use-case graphs (this branch): `docs/use-cases/` holds per-step
  hand-written SVG diagrams and folder READMEs for B-ngrok setup, publish,
  on-demand resolve/connect, lease switching loop and provider setup;
  `scripts/use_case_svgs.py` fails closed on XML, embed order, arrow
  boundaries and text overlap and runs in CI quality gates; decision 0150
  and wiki `use-cases.md`.
- #325 general gadget-agent skill (this branch): `.agents/skills/gadget-agent/SKILL.md`
  rewritten as a host-agnostic setup guide (directory/gadget/service concepts,
  config schema and limits, connection-kind catalog HTTP/WS/SSE/TCP/SSH plus
  directory WSS/SSE/webhook/pull, runnable providers, runit/systemd/launchd
  supervision, route/resolve/SSH verification) with the live Termux phone
  setup moved to an appendix; `AGENTS.md` route updated. Docs/tooling only.
- #109 T7.3 SSH→Termux rollout (partial; decision 0149, this branch): Go
  agent services gain optional `protocol` (`http` default, `tcp` Pinggy
  `tcp@free.pinggy.io`) with TCP local-upstream probe and TCP manifest
  constraints/upstream; live `phone-herdr` agent config adds `ssh-termux`
  localPort 8022 `protocol: tcp` and route `ssh-termux` `/ssh-termux`
  (`ssh`, `upstream=127.0.0.1:8022`, directory, pinggy) without
  restarting sshd; verified `/_resolve/ssh-termux` Pinggy TCP endpoint,
  SSH through `ssh-proxy` and direct Pinggy TCP with pinned key
  `SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`, and strict failure on
  wrong pin; NixOS SSH remains open (bore dead, needs next go-ahead).
  Also adds `.agents/skills/gadget-agent/SKILL.md` and routes it from
  `AGENTS.md` (#323).
- #321 live setup restore + adb route/domain CRUD (decision 0148, this
  branch): restores the #108 live phone setup (directory :8787, ngrok
  `t-shirt-selected-stingily.ngrok-free.dev`, ttyd `:7684` basic auth,
  `phone-herdr` gadget/Go agent pinggy, `herdr` `/herdr` gateway-login route);
  adds shell-only `create-route`/`update-route`/`delete-route`/`set-domain`
  reusing `RouteConflicts`/`RouterHandler` persistence and
  `RouterService.saveDirectoryDomain`, actor-tagged audit/change events and
  `status.domain` + `list-routes` upstream/notes; verified public domain
  `/_health`, unauthenticated `/herdr` 404, login redirect, Status OAuth quota
  and screenshot without restarting sshd/herdr or ngrok.
- #315 OAuth Connect visible state and loopback fallback (decision 0146, this
  branch): live failure was callback bind on occupied port 18787 (stale
  adb forward in the shared network namespace), not discovery/jsDelivr/client
  metadata (verified live). `NgrokOAuthFlow` prefers 18787 and falls back to
  an OS-assigned loopback port on `BindException`; `NgrokOAuthClient`
  authorizes/callback-validates/exchanges using the actual pending redirect
  URI; `MainActivity` keeps a token-free failed status shown in Settings and
  logs `ngrok OAuth` stages/failures to logcat; tests `NgrokOAuthTest`
  (occupied preferred port fallback) and `NgrokMcpWiringTest`; live phone
  verified pending, failed state, logcat, fallback-port authorization and
  connected status.
- #318 Status empty-state sense (decision 0147, this branch):
  `StatusAttentionTarget` + setup-gap attention tiles for missing domain,
  routes and ngrok token with Settings/Routes deep links; unconfigured domain
  hint/tap configures instead of copy; quota rows stack text above full-width
  bars with single-line local Period text; `AppStateStore` lifecycle
  transitions are idempotent so duplicate ui/system start events disappear;
  Status kill switch becomes a muted footer below recent events.
- #313 coverage trend all-point history (decision 0144, this branch):
  `scripts/coverage_history.py` renders every history point with unique
  `date commit[:7]` x-axis labels, a data-fitted y-axis and an all-points
  table (`Date | Commit | Line percent | Branch percent`);
  `scripts/coverage_summary.py --current-commit` excludes the current commit
  from delta so main pushes compare with the prior main row instead of
  `+0.0`; package table headers are verified; `scripts/verify-coverage-trend.sh`
  and `scripts/verify-ci-gates.sh` cover the new behavior and invalid options.
- #311 CI actions Node24 (decision 0143, this branch): `actions/setup-go`
  moves from Node20 v5.6.0 (`40f1582...`) to Node24 v7.1.0
  (`d8cbb804...`) in `build.yml` `verify` and `quality.yml` `agent` with
  cache inputs unchanged; all other action pins audited to latest Node24
  releases; `ci_wiring_check.py` gates workflow pins against the audited
  Node24 action table and `verify-ci-gates.sh` self-tests old setup-go and
  unknown action fixtures.
- #312 data-preserving install (decision 0145, this branch): `install.sh`
  verifies the installed APK signer certificate matches the new APK via
  `apksigner` and refuses a signing mismatch or versionCode downgrade before
  touching data, warns on release <-> debug switches, backs up app data to
  `out/backups` before install (debug `adb exec-out run-as` tar; release
  `adb backup -f ... -noapk` fallback with non-empty `ANDROID BACKUP` header;
  failed/canceled/empty backup aborts), installs with `adb install -r
  --no-incremental` (never uninstall/`pm clear`) and verifies
  `firstInstallTime` is unchanged; `build.sh` keeps both variants on one
  persistent signing keystore; `scripts/verify-ci-gates.sh`
  `check_install_script` fake-adb/apksigner/aapt tests cover fresh, debug and
  release backups, variant warning, mismatch, downgrade, backup failure, wipe
  detection and ordering; wiki architecture/scripts CONTEXT updated.
- #284 merge queue readiness and verify shard gating (decision 0142, this
  branch): merge queue activation is blocked because `MBanucu/phone-router`
  is a personal-account public repo; ruleset POST with `merge_queue` returns
  HTTP 422 `Invalid rule 'merge_queue': `; classic protection API has no
  queue field. Strict `main` protection stays `strict: true` and required
  checks now include `gates`, `agent`, `verify-classes` and the four
  `verify (...)` shard contexts (14 required checks, GitHub Actions app
  15368). Workflows add dormant `merge_group` triggers, stable
  `verify (${{ matrix.shard }})` names, shared docs-only skip-with-success
  and heavy-step gating for `verify-classes`/`verify`, `test-presence`
  merge-group base/head fallback and conventional-commits merge-group
  success notice; `ci_wiring_check.py` + `verify-ci-gates.sh` cover it.
- #297 ngrok MCP OAuth QuotaSource flow (decision 0141, this branch):
  `NgrokOAuthDiscovery` (RFC 9728 protected-resource metadata + RFC 8414/OIDC
  authorization-server metadata, resource/scope/issuer/https/PKCE S256/public
  client validation), `NgrokOAuthClient` (public PKCE S256 client using hosted
  Client ID Metadata Document `config/ngrok-oauth-client.json`, state/resource
  indicator, authorization-code exchange, rotating refresh tokens, optional
  remote revoke), `HttpsNgrokOAuthTransport` (bounded, no redirects/cookies),
  `NgrokOAuthCallbackServer` (loopback-only bounded one-shot callback),
  `NgrokOAuthFlow` (callback + exchange + app-private token save with
  credential-change fencing), `OAuthTokens`/`OAuthTokenStore`/Android
  `NgrokOAuthTokenStore`, and `OAuthQuotaSource` (expiry/401 refresh once,
  reject/clear invalid_grant, no resurrection after clear) wired first in
  `RouterService` AUTO chain before PAT/local with credential generation
  immediate refresh; `SettingsPanel` ngrok subpage adds OAuth status, Connect
  ngrok OAuth and Revoke / clear OAuth buttons wired through `MainActivity`,
  clearing quota cache and auditing redacted token update, never sending
  dashboard session cookies; Status keeps labeled `OAUTH`/`CACHED_OAUTH`
  sources; tests `NgrokOAuthTest`, `NgrokOAuthServerTest`, `QuotaSourceTest`,
  updated `NgrokMcpWiringTest`, `ServerSettingsTest`,
  `SettingsScreenWiringTest`, plus existing MCP/quota tests.
- #306 Status tiles, quota rows and nav centering (decision 0140, this
  branch): Needs attention is a section label plus one tappable problem tile
  per route/provider/settings issue with since/cause; degraded providers open
  provider detail via `ProvidersPanel.showDetail`; ngrok quota card shows
  `Source:`/`Status:` lines plus one inline row (label, value/limit, % and
  bar) each for Requests/Bytes/TCP/Period, with the Period bar tracking elapsed
  UTC billing-month fraction and the old duplicate text block/bars removed;
  bottom navigation icons centered above labels; tests
  `StatusViewModelTest`, `NgrokQuotaViewModelTest`, `NavShellWiringTest`,
  `NgrokMcpWiringTest`.
- #303 fast iterative test.sh (decision 0139, this branch): single-JVM
  `TestRunner` through reflection with single-JVM isolation audit
  (`test_isolation_audit.py`), content-hash incremental compile cache under
  `out/test-cache/` (`test_compile.py`), fail-closed `--only`/`--affected`
  test selection (`test_selector.py`), `--fast` (no JaCoCo/report/gate) and
  `--parallel [N]`/`--jobs N` single-JVM shards with merged JaCoCo execs;
  local default skips coverage, `--coverage` opts in and CI default/workflow/
  `verify-coverage.sh` keeps the line >= 85% / branch >= 70% gate enforced by
  `ci_wiring_check.py`; `fast-tests` skill added and routed from `AGENTS.md`;
  phone timings 691 s baseline -> 279 s fresh default (1 s focused `--only`,
  122 s parallel coverage), tests in `scripts/verify-ci-gates.sh` plus
  `ProcessRunnerTest` pid-file race fix.
- #273 Providers + Audit screen (decision 0136, this branch):
  `ProvidersPanel` renders clickable provider tiles only (active/degraded/
  standby/not configured, lifetime/protocols/account summary, active endpoints
  and quota/usage plus labeled ngrok control-plane quota meter) and a detail
  page with Overview, Quota & usage, Serving now + routes using provider,
  observed-session Health history & selection, Configuration, Copy last
  hostname/View routes/Audit entries actions and no list buttons;
  `ProviderQuotaEntry` carries combined registry/endpoint `EndpointHealth`
  from `ProviderQuotaCatalog`; `AuditLogPanel` adds All/Routes/Tokens/Auth/
  System category chips newest-first paging, `actor: ui|adb|...` tags,
  header Export (share/save redacted filtered entries) and `Load older
  entries`; `MainActivity` refreshes both panels live from shared snapshots
  and `ShellControl.status` adds `providers`/`ngrokQuota` JSON from
  `RouterService.appState()`; tests `ProvidersViewModelTest`,
  `ProvidersNavigationTest`, `ProviderAuditEntriesTest`,
  `ProvidersScreenWiringTest`, updated `AuditLogViewModelTest`,
  `ProviderQuotaCatalogTest`, `ShellControlTest`, `AuditUiWiringTest`,
  `NavShellWiringTest`, `AdbControlWiringTest`.
- #274 Settings screen (decision 0138, this branch): `SettingsPanel` renders
  clickable section tiles only driven by `core.ui.SettingsNavigation`,
  `SettingsListTile` and `SettingsViewModel`/`SettingsView` — Reliability,
  ADB control surface, Ngrok account usage, Ngrok domain, Directory lifecycle
  and Danger zone — each opening a focused subpage with controls, back link
  and scroll reset. Reliability preserves battery exemption status/request,
  adds persisted `BootRestartPreference` boot restart switch gating
  `BootReceiver` and required disabled foreground-notification switch; ADB
  subpage shows copyable exact `content call` examples from
  `SettingsViewModel.adbCommands()`; ngrok token/quota source + domain +
  lifecycle controls are preserved; danger zone confirms directory-token
  copy/rotate, leak-rotate and kill switch/re-enable with blast radius.
  `SettingsPanel.refresh(snapshot)` redraws list summaries and updates open
  subpage controls in place so adb actions sync live without dropping typed
  input. Tests `SettingsNavigationTest`, `SettingsViewModelTest`,
  `BootRestartPreferenceTest`, `SettingsScreenWiringTest` plus updated wiring
  tests.
- #299 ngrok MCP quota fetch fix (decision 0135, this branch): Streamable HTTP
  initialize/session + protocol/method/tool headers, current-UTC billing-cycle
  `platform_get_usage` args (`start_time`/`end_time`/context), official
  YAML-style meter report + robust SSE (CRLF/CR/comments/BOM/arrays) parsing,
  trimmed token use, and bounded token-free fetch errors surfaced in Status
  `Fetch error:` text plus one `ngrok-quota-error` audit per new failure
  transition and RouterService log instead of silent local offline fallback;
  tests `NgrokMcpClientTest`, `NgrokMcpServerTest`, `QuotaSourceTest`,
  `NgrokQuotaMonitorTest`, `NgrokQuotaViewModelTest`, `AppStateStoreTest`,
  `AuditActionTest`, `NgrokMcpWiringTest`.
- #272 Gadgets & Tokens screen (decision 0134, this branch): `GadgetsPanel`
  renders clickable list tiles only plus a sticky Add gadget footer pinned
  above the bottom navigation while the list scrolls (hidden on
  detail/create/reveal), and a detail
  page with Connection & token (Session, Snapshot, masked Token id, Token
  created with `via ui`/`via adb`, Default provider) and Routes & endpoint
  (owned routes, Current endpoint, Generation, Endpoint expires, Health)
  plus Copy token id / Audit entries dialog / confirmed Revoke gadget...
  actions; create flow validates name/provider fail-closed and reveals the
  plaintext token once on a reveal page with Copy token / Dismiss new token;
  `GadgetSummary` carries masked token id and audit-backed creation origin,
  `GadgetPresence` (AgentService connected + last seen) publishes on the 1 s
  tick into `AppStateSnapshot`, so adb create/revoke and agent presence
  update the open screen live; Settings keeps directory token copy/rotate;
  tests `GadgetsViewModelTest`, `GadgetsNavigationTest`,
  `GadgetCreateFormValidatorTest`, `GadgetAuditEntriesTest`,
  `GadgetsScreenWiringTest`, updated `TokenManagementViewModelTest`,
  `TokenManagementWiringTest`, `NavShellWiringTest`.
- #271 Routes screen (decision 0132, this branch): `RoutesPanel` renders
  clickable list tiles only (`core.ui.RoutesViewModel`/`RoutesListTile`),
  detail with health/expiry/provider and ranked resolution candidates
  (`RouteDetailView`/`CandidateMergeStrategy` filtered by shortcut mode), and
  `RouteEditorPanel` grouped into Basics/Tunnel/Handover/Access cards with
  form-only presets shown only when creating and confirmed delete at the
  editor bottom; `core.ui.RoutesNavigation` owns list/detail/editor back
  transitions; `ServiceCatalog` carries `Optional<Route>` so list/detail
  refresh live from `AppStateStore` snapshots (offline configured routes stay
  visible); `RoutesViewModel` resolve preview, `RouterService.rotateRoute`/
  `RouterHandler.rotateService` per-route managed/agent rotation with
  `rotate-route` audit/event/badge, and adb `list-routes` + `rotate` parity;
  tests `RoutesViewModelTest`, `RoutesNavigationTest`,
  `RoutesScreenWiringTest`, `RouteRotationTest`, updated `ServiceCatalogTest`,
  `RouteUiWiringTest`, `ServiceListWiringTest`, `NavShellWiringTest`,
  `ShellControlTest`, `AppStateStoreTest`, `AuditActionTest`,
  `AdbControlWiringTest`.
- #294 ngrok account quota via MCP (decision 0133, this branch): QuotaSource
  SPI (`OAuthQuotaSource` interactive OAuth #297, `PatQuotaSource`,
  `LocalQuotaSource`) with Settings selection and AUTO fallback OAuth -> scoped
  PAT -> local counting; Status meter fetches real current-cycle
  usage/limits (`platform_get_usage` + `platform_get_limits`) from
  `https://mcp.ngrok.com/mcp` over JSON/SSE with a Settings-entered or
  app-external `ngrok-token` file imported app-privately and deleted, caches
  last fetch/source + timestamp, labels source/cached/offline/selected local
  fallback counts, discards stale token/source races, redacts audit/export
  tokens, and runs async fetches off the 1 s tick; tests `NgrokMcpClientTest`,
  `QuotaSourceTest`, `NgrokQuotaMonitorTest`, `NgrokTokenTest`,
  `NgrokQuotaViewModelTest`, `NgrokMcpWiringTest`.
 (feat(ngrok): fetch account quota via MCP with source fallback (#294))
- #283 verify-script sleeps/timeouts audit (decision 0129, this branch):
  `RotationLiveVerify` forced lifetime 2m -> 5s (acquire 4.25s) with
  `elapsed >= dueAt - startedAt`; `verify-coverage-trend.sh` uses a
  deterministic JaCoCo fixture instead of rerunning `./test.sh` (coverage
  gate stays in `test` and `verify-coverage.sh`); command-channel,
  supervised-mode, handover and live-fetch fixtures replace fixed sleeps with
  bounded condition waits; `ci_wiring_check.py` + `verify-ci-gates.sh` gate
  fixed numeric sleeps and the coverage/trend `./test.sh` wiring.
- #282 docs-only path filter (decision 0128, this branch): `build.yml`
  `changes` job uses SHA-pinned `dorny/paths-filter` with
  `some-with-excludes` and `'**'`/`'!docs/**'` so `docs/**`-only PRs print
  skip notices and skip `test`/`verify-classes`/`verify`/`build`; required
  `test` and `build` jobs remain `always()` and report success, every
  non-`docs/` path or filter failure runs full CI, quality jobs stay
  unconditional; `scripts/ci_wiring_check.py` and `verify-ci-gates.sh` enforce
  and self-test the wiring.
- #270 bottom navigation shell + Status screen (decision 0130, this branch):
  six destinations Status/Routes/Gadgets/Providers/Audit/Settings in
  `BottomNavigationBar`/`core.ui.NavigationViewModel` with per-tab unread
  counts and saved selection; complete Status screen from
  `core.ui.StatusViewModel`/`StatusView` (directory health/domain/listening,
  route health, needs attention, ngrok-only quota meter card via
  `NgrokQuotaViewModel` showing directory-counted requests/bytes vs 20k/1GB,
  confirmed kill switch, recent events, synced indicator); per-provider quota
  stays on Providers; Settings domain card stores normalized
  `directory_domain`; `core.ngrok.NgrokQuotaTracker`/`NgrokUsageListener` count
  ngrok control-plane requests/raw bytes vs 20k/1GB persisted per UTC month
  (decision 0131); other destinations host existing sections as-is; dark
  `AppTheme`; tests `StatusViewModelTest`, `NavigationViewModelTest`,
  `NgrokQuotaViewModelTest`, `NgrokQuotaTest`, `HttpTrafficListenerTest`,
  `NavShellWiringTest`.
- #280 parallel verify shards with shared compiled core classes (decision 0125,
  this branch): `verify-classes` compiles core once to `out/verify-classes`
  and uploads `verify-classes`; the `verify` matrix shards (`local`,
  `coverage`, `coverage-trend`, `rotation`) consume it through
  `PHONE_ROUTER_CORE_CLASSES`; `scripts/verify-java.sh` validates prebuilt
  classes fail-closed and compiles only fixture sources; explicit live
  exclusions and `ci_wiring_check.py` shard/artifact/direct-javac checks
  updated.
- #269 shared app state store + change notifications (decision 0127, this
  branch): Android-free `core.state.AppStateStore` holds the shared
  `AppStateSnapshot` (running/kill switch, services, quota, tokens, bounded
  recent `AppChange` events, per-screen unread badges, change sequence) with
  `ChangeActor` (`ui`/`adb`/`system`) and `AppScreen` destinations; UI and adb
  are equal callers through actor-tagged `RouterService` store operations;
  adb gadget/directory-token actions record `actor=adb` audit entries;
  `MainActivity` renders from the snapshot with live badge, Status recent
  events and adb toast. Foundation for #270-#274; the shell and Status screen
  landed in #270. Tests `AppStateStoreTest`, `TokenManagementViewModelTest`,
  `GadgetTokensTest`, `AuditActionTest`, updated wiring tests.
- #266 shell-only adb control surface (decision 0124, this branch): exported
  `ShellControlProvider` guarded by `android.permission.DUMP` and
  `Binder.getCallingUid()` shell/root check dispatches `status`, `list`,
  `create-gadget`, `revoke-gadget`, `rotate-directory-token`, `start`, `stop`,
  `leak-rotate` and `kill-switch-on/off` through Android-free
  `core.control.ShellControl` reusing `RouterService` shared state; plaintext
  tokens only in adb result extras; `RouterService` exported with DUMP
  permission for shell `am start-foreground-service` cold start/re-enable
  (Android 12+ blocks background FGS starts from the app); shared observable
  state (now `AppStateStore`, #269) plus `MainActivity` resume refresh and
  observation sync open or later UI; exact `adb shell content call`/`am` commands in
  `docs/wiki/adb-control.md`; tests `ShellControlTest`,
  `TokenManagementViewModelTest` adb-create UI sync and
  `AdbControlWiringTest`.
- #107 Epic 7 step 1 loopback smoke verifier (decision 0123, this branch):
  `scripts/verify-smoke.sh` + `scripts/verify-smoke.py` + Java `SmokeVerify`
  fixture run the real Go agent/fake tunnel, Go subscriber daemon and loopback
  dummy HTTP service through register → resolve → redirect → forced rotation →
  ACK → retire, with `FAIL verify-smoke: <stage>` on breakage and CI `verify`
  wiring; no ngrok/public tunnel/domain move.
- #102 quota meter + audit viewer/export (decision 0097, this branch):
  `ProviderQuotaCatalog`/`ProviderQuotaViewModel` join provider capabilities
  with endpoint counts and render honest `quota: unknown`;
  `RouterService` publishes the quota snapshot on the 1 s tick and clears it
  on stop/failure; `AuditLogViewModel` paginates the capped audit log;
  `AuditExport` redacts secrets and private addresses; `MainActivity` hosts
  the quota `TextView` and `AuditLogPanel` share/file export alongside the
  token management UI.
- Leak-rotation one-tap and kill switch (#105, decision 0120) in review:
  `core.LeakRotation` rotates managed tunnels with immediate LEAK retirement
  and orders agent `rotate-now`; `core.KillSwitch` persists the engaged flag
  before stopping managed tunnels, ordering agent teardown with endpoint
  withdrawal, stopping directory listeners, and recording audit/alert events;
  `reenable` clears the flag and `BootReceiver` blocks restart until then;
  main UI has confirmed rotate-all and kill-switch actions plus re-enable.
  Tests `LeakRotationTest`, `KillSwitchTest`, `EmergencyAgentOrdersTest`,
  `TunnelRotationLoopTest`, `AuditActionTest`,
  `EmergencyControlsWiringTest`, `KillSwitchWiringTest`.
- #104 network-change reconnect (decision 0122): debounced interface-set diff
  loop with `ReconnectBackoff` (1 s→30 s, 0.5 jitter),
  `TunnelSupervisor.reprobeAndRestartUnhealthy` for unhealthy managed tunnels,
  agent control-socket close/reconnect via `AgentService`, `RouterService` 1 s
  tick wiring; tests `ReconnectBackoffTest`, `NetworkChangeReconnectTest`, `NetworkReconnectSupervisorTest`,
  `AgentReconnectTest`, `NetworkChangeWiringTest`, `NetworkChangeServiceWiringTest`.
- #173 wiki lint pass: script/CI wiring, skill checklist, state/wiki stale
  claim fixes and ICM audit follow-up issues (this branch).
- #251 ICM folder contracts (this branch): root, `docs/`, `docs/wiki/` and
  code shelf `app/`, `agent/`, `scripts/`, `test/`, `config/`, `_tools/`
  `CONTEXT.md` contracts added; `scripts/wiki_lint.py` fails closed on
  missing, empty, oversized, H1-less or broken-link contracts with bad
  fixtures in `scripts/verify-ci-gates.sh`; no files moved.
- M5.1 Agent (#87): #88 Go agent skeleton merged (#237); #89 Go WSS client
  in review (decision 0085) — connects `/_agent` with the gadget bearer,
  declares supervised per-service manifests, strictly parses
  admission/lease, fails closed on error/malformed frames, 1008/protocol
  closes and 4xx handshakes, reconnects transport drops with 1 s→30 s
  backoff+jitter, handles ping/pong and context cancellation, and runs by
  default in the CLI; real Java fixture verifier `scripts/verify-agent-client.sh`.
  #90 Go tunnel spawn/registration in review (decision 0087): per-service
  provider argv templates without a shell, Java-equivalent endpoint parsing
  and server-rule address validation, local upstream health probe before
  register, register frame + reconnect re-registration, exponential-backoff
  restart on tunnel death, process-group tree kill on shutdown/revoke/teardown;
  heartbeat/rotation/ACK (#91) next.
- M5.2 Resolver (#93): #94 lookup CLI and #95 candidate probing merged
  (decisions 0113/0086); #96 subscriber daemon + atomic 0600 token-free
  cache file + post-fsync `endpoint.ack` + generation-monotonic apply +
  reconnect snapshot reconcile + stale-cache age warning + pull fallback
  polling in review (decision 0088); #97 SSH ProxyCommand subcommand (`ssh-proxy`,
  TCP candidates only, Go pipe, fail closed exit 4) + pinned host key docs,
  example `ssh_config` and `verify-ssh-proxy.sh` in review (decision 0090).
  restart on tunnel death, process-group tree kill on shutdown/revoke/teardown.
  polling in review (decision 0088).
  #91 Go heartbeat/rotation/orders in review (decision 0115): heartbeats at
  leaseWindow/3, clock-skew fallback, reconnect + live tunnel re-registration
  on heartbeat/transport/deadline-rotation failure, `rotate-now`/deadline
  replacement with ACK after register and old process-tree retirement,
  `supervise` ordered provider failover and per-service serialized rotation on
  the lifecycle context.
  #92 Go phone-unreachable behavior in review (decision 0116): lifecycle-owned
  deadline rotation keeps tunnels serving and rotates offline on the last
  `rotateBy`/lease policy, queues endpoint changes and offline rotations without
  error, re-registers only the current endpoint after reconnect, and keeps
  reconnect retries/logs on the capped 1 s→30 s cadence.
- M2.1 Agent WSS (#36): #37 WSS upgrade/echo, #38 manifest admission/lease,
  #39 register endpoint, #40 heartbeat/lease expiry, and #41 reconnect
  reconciliation merged (M2.1 done).
- M2.2 Events (#42): #43 `/_events` subscribe with per-service ACL merged;
  #44 snapshot on subscribe merged; #46 replay log + `since` resume merged;
  #45 endpoint.changed push merged; #47 snapshot fallback beyond the replay
  window merged; #48 SSE variant with short-lived ticket merged.
- M2.3 Commands + ACK handover (#49): #51 handover state machine merged;
  #53 per-service handoverMode merged; #50 command channel merged; #52
  handover wiring to events + registry flip/retire merged.
- M2.4 Webhooks (#54): #55 HMAC-signed event POST + timestamp merged;
  #56 retry cap + backoff + SSRF guard merged.
- M3.1 Provider runners (Epic 3): #166 tunnel provider plugin SPI,
  registry and capability table merged; #59 process-runner abstraction
  merged (#201); #60 cloudflared runner merged (#202); #62 Pinggy ssh -R
  runner merged (#203); #63 localhost.run + Serveo ssh -R runners merged
  (#204); #64 phone-managed service config + tunnel supervisor merged
  (#205); #61 repurposed (bore.pub DNS dead) to Tailscale serve runner +
  zrok evaluation, merged (#209); shared `ProcessTunnelRunner` extracted.
- M3.2 Rotation + failover (Epic 3): #167 provider selection strategy per
  service merged; provider lifetime table + 85% acquire formula #66 merged
  (#206); through-tunnel health check before flip #67 merged (#207); #194
  health probe SPI, built-in probes and per-service strategy merged (#208);
  rotation loop #68 merged (#210); supervised mode #70 merged (#211);
  failover #69 in review.
- M3.3 ngrok control plane (Epic 3): #72 ngrok-java spike evidence recorded
  (1.2.1 loads on phone Termux JVM; no session started; decision 0071);
  external agent path #73 merged (#213, decision 0072).
- M4.1 Candidate publisher (Epic 4): #195 CandidateSource SPI/sources/merge/
  publisher merged (#215, decision 0108); #78 agent-registered LAN/overlay
  candidates stored in endpoint record and returned by resolve (decision 0074);
  #76 local interface enumeration (hotspot/Wi-Fi/USB) + service log line merged
  (#223, decision 0075); #77 endpoint candidate publication with TTL,
  withdrawal, `candidates.changed` events and RouterService tick wiring in
  review (decision 0109).
- Auth wiring fix (#216): directory token provisioned on first start (hash at
  rest, plaintext logged once), `/_admin`-only directory TokenAuth with
  per-gadget auth on `/_agent`/`/_events` and filtered public `/_resolve`,
  unknown gadget close 1008, gadget+deadline-bound command ACKs, and global
  plus per-identity failed-auth throttling (decision 0076).
- Resolution safety (#219): fail-closed redirects and auth, read-time expiry
  with 1 s withdrawal tick, address/publicPath validation, HTTP header CR/LF
  rejection, endpoint ownership fencing, withdraw/revoke/import audit+events,
  bounded paginated audit log, and tokenHash-free Gadget JSON; decision 0077,
  in review.
- Agent protocol wiring (#217): `/_agent` dispatches `manifest`/`register`/
  `reconnect`/`heartbeat`/`command.ack` (unknown type error + close),
  `AgentService` wires admission/registrar/reconciler/heartbeat/expiry/
  commands, 1 s tick sweeps overdue commands and expired leases,
  rotate/teardown/revoke issue from handover/supervisor/revocation paths,
  `WebhookNotifier` delivers `WebhookDelivery`/`WebhookPoster` events on
  flips/retirements with the production SSRF guard, end-to-end
  `AgentWiringTest` covers the fake-gadget socket flow (decision 0079).
- M4.2 LAN door (#80): `LanForwarder` binds hotspot/Wi-Fi/USB private
  addresses only, forwards TCP to loopback upstreams for authorized
  managed/registered services, follows the 1 s interface tick, caps workers,
  closes idle connections and fails closed on bind/SSRF checks; decision
  0110.
- Server hardening (#220): JSON depth cap 64, bounded async event subscriber
  queues with deferred subscribe-before-replay dedupe and revocation socket
  closure, async bounded webhook delivery, atomic event-log sequence insert,
  webhook resolve-once pinning/no redirects/complete ranges, parser
  Transfer-Encoding and duplicate Content-Length rejection with normalized
  header names, absolute request deadline, per-identity connection cap,
  WebSocket idle ping timeout, buffered WS bytes reuse, and `Secure` session
  cookies; decision 0080, in review.
- Tunnel runtime hardening (#218): all built-in runners wired through
  `BuiltInTunnelProviders`, protocol-keyed registry and TCP health probe,
  per-service rotation backoff with atomic cleanup and non-blocking
  supervisor I/O, direct process-exit death detection with descendant kill,
  shared hardened SSH lifecycle (`ExitOnForwardFailure`, app-private
  known_hosts), Pinggy parser bounds and running lease renewal; decision
  0078, in review.
- M4.2 LAN directory (#81): `LanDirectoryServer` additionally serves the
  shared directory handler on up hotspot/Wi-Fi/USB private addresses on the
  directory port, reconciled by the 1 s service tick (never wildcard,
  cellular or public; fail closed; bind/close on interface toggle/shutdown);
  auth chain, session store and failed-auth throttle shared with loopback,
  `Secure` session cookies so plain-HTTP LAN fails closed; decision 0081,
  in review.
- M4.2 mDNS advertisement (#82): `ServiceAdvertisement` models
  `_phone-router._tcp` directory + shortcut records with minimal role/service
  TXT only; `MdnsAdvertisementLoop` advertises only while private LAN/hotspot
  interfaces are up, withdraws on down/close, re-registers on network address
  changes, retries async failures fail-closed and unregisters stale late
  successes; thin Android `NsdManager` adapter wired into the 1 s `RouterService`
  tick; decision 0082, `scripts/verify-mdns.sh` notes
  `avahi-browse -rt _phone-router._tcp`.
- AuthProvider SPI (#198, decision 0091): `core.auth.AuthProvider` with
  `AuthProviderRegistry`, per-surface `AuthSelectionConfig`/`AuthStrategy` and
  fail-closed `AuthProviderSelector`; built-in bearer and directory-login wrap
  existing checks without changing throttling/privacy/ACL, mTLS/Tailscale/basic
  are capability-declared unavailable stubs that reject, and `RouterService`/
  `RouterHandler` wire shared registry/config through admin, browser, resolve,
  agent and events surfaces.
- Alert channels (#199, decision 0092): `core.alert.AlertChannel` SPI
  (`android-notification`, `webhook`, `email`, `ntfy`, `log-only`),
  registry/capability table, severity routing strategy with dedupe +
  per-service rate limits, safe payloads (no secrets/private addresses),
  built-in log-only/webhook (SSRF-guarded `WebhookDelivery`)/thin Android
  notification adapter and fail-closed email/ntfy stubs; rotation/leak/
  failure alerts wired from handover, supervisor and rotation paths,
  `AlertWiringTest` + `AlertChannelTest`/`AlertWebhookChannelTest`.
- Control-plane transport SPI (#197, decision 0089):
  `core.controlplane.ControlPlaneTransport` with four built-ins (`ngrok`,
  `cloudflare-quick`, `tailscale-serve`, `direct-lan`) wrapping existing
  paths, capability/status reporting, ordered fallback strategy with
  fail-closed selector, and `GET /_admin/control-plane` status wired through
  `RouterHandler`/`RouterService`; no tunnel started and activation staged for
  Epic 7, default behavior unchanged.
- M4.3 shortcut modes (#84): `shortcutMode` enforced on every surface — tunnel
  start/stop, resolve public/local candidates, redirect, forwarder, LAN
  directory and mDNS; runtime mode flips take effect next tick; decision 0084,
  `ShortcutModeTest`.
- Resolver lookup CLI (#94): `phone-router-agent resolve <service> [--json]`
  fetches `/_resolve/<service>` with config/env bearer token, bounded 5 s
  timeout, no redirects, strict validated response; prints endpoint,
  generation, expiry countdown and candidates in returned rank order (or
  JSON), never the token, with distinct exit codes 3 not found / 4
  unreachable / 5 auth; decision 0113, in review.
- Resolver candidate probing (#95): `resolve <service> --probe` walks
  returned candidates best-first with TCP-connect/HTTP-HEAD probes, 500 ms
  per-candidate and 2 s overall deadlines, no bearer/redirects/out-of-list
  probing, prints chosen + probe results (`--probe --json` adds `chosen` and
  `probes`), exits 4 when none reachable, and keeps an in-memory cache keyed
  by service+candidate+generation (30 s negative / 5 s positive, capped by
  expiry, generation change invalidates); decision 0086, in review.
- Parallel driving: up to 3 freebuff sessions (usage meter), one git
  worktree per issue; idle tabs hold concurrent-session slots, close them.
- Epic 6 (#98): #99 service list UI (PR #249, decision 0117), #100 route
  editor UI (PR #255, decision 0094), #101 token management UI (PR #257,
  decision 0095), #103 battery exemption + boot restart (PR #260,
  decision 0096), #199 AlertChannel SPI (PR #250, decision 0092), #254
  health probe wiring (PR #259, decision 0118) and #173 wiki lint pass
  (PR #253, decision 0093) are merged; #102 quota meter + audit viewer/export
  is on this branch (decision 0097).
- #173 wiki lint follow-ups: #252 duplicate decision numbers renumbered
  (0098-0118 with history notes) and gated by `wiki_lint.py`; #251 folder
  contracts in flight (this branch).

## Next
- Epic 7 (#106) only with Michael's go-ahead per step: smoke script (#107)
  and move ngrok dev domain (#108) done; SSH→Termux verified in #109 and
  SSH→NixOS remains (choose a live replacement for dead bore), website/app
  HTTP routes (#110), own-domain DNS TXT/CNAME/zrok/Tailscale/proxy fallback
  (#111).

## Blockers / open
- Merge queue blocked on personal-account repo (#284, decision 0142):
  ruleset API rejects `merge_queue` with HTTP 422 `Invalid rule
  'merge_queue': `, classic branch protection has no queue setting, and
  GitHub requires an organization-owned public repo (or Enterprise Cloud
  private org repo). Strict up-to-date checks remain enabled; moving the
  repository to an organization is an owner decision.
- Epic 7 migration/rollout waits for Michael's explicit go-ahead; never
  start ngrok or move the dev domain without him. SSE flushing through ngrok
  is unverified.
- Embedded ngrok-java spike (#72, decision 0071) closed with evidence:
  1.2.1 loads on the phone Termux JVM but live session/listener/SSE and APK
  packaging remain unverified. External ngrok agent in Termux (#73, decision
  0072) is the current control-plane path/fallback.
- HealthProbe SPI (#194, decision 0106) is wired into production tunnel
  checks through `HealthProbeTunnelProbe`, `BuiltInHealthProbes` and
  `TunnelHealthStrategies` (#254, decision 0118); `HttpTunnelHealthProbe`
  remains tested compatibility code only.
- SSH data plane: bore.pub DNS dead (2026-12-18 REFUSED); #61 repurposed to
  Tailscale serve + zrok; `ssh-proxy` (#97, decision 0090) covers direct TCP
  candidates with pinned host keys; no single remote SSH provider replacement
  is chosen yet.
- ICM structural findings from #173 are closed: duplicate decision record
  numbers (#252) are renumbered and gated by `wiki_lint.py`; missing folder
  `CONTEXT.md` contracts (#251) are added and lint-gated on this branch.
- Parallel driving: up to 3 freebuff sessions, one worktree per issue; check
  open PRs before allocating the next decision number to avoid collisions.
