# State checkpoint

Updated: 2026-12-18. Update at every milestone boundary.

## Done
- Epic 1 / M1.1 Scaffold + CI (#2): Java skeleton, vendored termux-apkbuild,
  CI build/test, adb install.
- M1.2 tasks: HTTP/1.1 core (#10), RouterService foreground service (#11),
  Start/Stop UI (#12), server in service on 127.0.0.1:8787 (#13),
  GET /_health (#14), bind-address setting (#15), formatter gate (#122).
- M1.3 Registry + persistence (#16): data classes (#17), SQLite route DAO
  (#18), endpoint DAO with atomic generation flip (#19), stale-generation
  fencing (#20), admin routes CRUD (#21), registry export/import (#22).
- M1.4 Auth (#23): #24 token hashing, #25 middleware, #26 revoke,
  #28 rate limit, #27 directory login merged (M1.4 done).
- M1.5 Resolution (#29): #31 overlap, #30 /_resolve, #34 audit log, #32
  redirect, #33 deep-path merged (M1.5 done).
- Process: protected main, conventional commits, TDD red-green, clean-code
  skill, native issue-status automation, quality gates
  (format/architecture/test-presence) required.
- Hardening brought forward (#163): bounded HTTP connection workers
  (executor cap 64, 503 over cap) merged.
- Release build hardening (#164): release APK is non-debuggable; `./build.sh
  debug` keeps the debuggable dev APK for `adb run-as`.
- Coverage measurement (#165): `./test.sh` runs JaCoCo 0.8.16 and writes a
  report plus summary to `out/coverage/` (report only, no gate); CI publishes
  the summary and uploads the `coverage-report` artifact.
- Coverage gate (#189): `./test.sh` and CI fail when JaCoCo line coverage
  < 85% or branch coverage < 70% (`scripts/coverage_gate.py`); the summary
  adds a mermaid line/branch/method bar chart and per-package method column.
- Coverage trend (#192): main pushes append coverage rows to `history.csv`
  on the orphan `coverage-history` branch; the step summary shows a mermaid
  line trend of the last 30 points and PRs show delta vs latest main.
- Private address visibility (#85): central `AddressPrivacy` host+kind
  classification, `TokenEndpointAuthorizer` (directory bearer, owning gadget
  bearer or valid session gets full view; anon/other gadget filtered fail-closed),
  filtered `/_resolve` fallback/candidates and 404 private endpoints, private
  redirect gating with shared session store, owner-only events/SSE full view,
  public-only webhook payloads skipping private endpoints; decision 0083.

## In flight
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
  (decisions 0084/0086); #96 subscriber daemon + atomic 0600 token-free
  cache file + post-fsync `endpoint.ack` + generation-monotonic apply +
  reconnect snapshot reconcile + stale-cache age warning + pull fallback
  polling in review (decision 0088); #97 SSH ProxyCommand subcommand (`ssh-proxy`,
  TCP candidates only, Go pipe, fail closed exit 4) + pinned host key docs,
  example `ssh_config` and `verify-ssh-proxy.sh` in review (decision 0091).
  restart on tunnel death, process-group tree kill on shutdown/revoke/teardown.
  polling in review (decision 0088).
  #91 Go heartbeat/rotation/orders in review (decision 0088): heartbeats at
  leaseWindow/3, clock-skew fallback, reconnect + live tunnel re-registration
  on heartbeat/transport/deadline-rotation failure, `rotate-now`/deadline
  replacement with ACK after register and old process-tree retirement,
  `supervise` ordered provider failover and per-service serialized rotation on
  the lifecycle context.
  #92 Go phone-unreachable behavior in review (decision 0090): lifecycle-owned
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
  publisher merged (#215, decision 0072); #78 agent-registered LAN/overlay
  candidates stored in endpoint record and returned by resolve (decision 0074);
  #76 local interface enumeration (hotspot/Wi-Fi/USB) + service log line merged
  (#223, decision 0075); #77 endpoint candidate publication with TTL,
  withdrawal, `candidates.changed` events and RouterService tick wiring in
  review (decision 0078).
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
  0079.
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
  unreachable / 5 auth; decision 0084, in review.
- Resolver candidate probing (#95): `resolve <service> --probe` walks
  returned candidates best-first with TCP-connect/HTTP-HEAD probes, 500 ms
  per-candidate and 2 s overall deadlines, no bearer/redirects/out-of-list
  probing, prints chosen + probe results (`--probe --json` adds `chosen` and
  `probes`), exits 4 when none reachable, and keeps an in-memory cache keyed
  by service+candidate+generation (30 s negative / 5 s positive, capped by
  expiry, generation change invalidates); decision 0086, in review.
- Parallel driving: up to 3 freebuff sessions (usage meter), one git
  worktree per issue; idle tabs hold concurrent-session slots, close them.

## Next
- M2.2: close milestone #42 after #48 merged.
- M2.3: close milestone #49 after #52 merged.

## Blockers / open
- Embedded ngrok termination spike closed (#72, decision 0071): ngrok-java
  1.2.1 loads on the phone JVM, but live session/listener/SSE and APK
  packaging are unverified. External ngrok agent in Termux (#73, decision
  0072) is the current control-plane path/fallback with script, config
  template and dry-run validation ready. Never start ngrok or move the dev
  domain without Michael.
