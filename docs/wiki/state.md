# State checkpoint

Updated: 2026-12-18. Update at every milestone boundary.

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
  EventTransport SPI (#196, PR #241, decision 0086), HealthProbe SPI
  (#194/PR #208, decision 0068) wired into production tunnel checks via
  `HealthProbeTunnelProbe` (#254, decision 0095),
  service list UI (#99, PR #249, decision 0091) and parallel worktree
  driving.
- Wiki lint adoption (#173): `scripts/wiki_lint.py` fails closed on broken
  links, orphan wiki pages, invalid state checkpoint structure/stale Done
  markers, invalid/unindexed decision records and missing decision
  references; CI `wiki` job runs it alongside the log-index check;
  `llm-wiki` skill carries the epic-boundary checklist.

## In flight
- Epic 6 (#98) started: #99 service list UI merged (PR #249, decision
  0091); #199 AlertChannel SPI (PR #250) is in review on a parallel branch.
- #173 wiki lint pass: script/CI wiring, skill checklist, state/wiki stale
  claim fixes and ICM audit follow-up issues (this branch).

## Next
- Epic 6 (#98) remaining: #100 add/edit route UI + templates, #101 token
  management UI, #102 quota meter + audit log viewer/export, #103 battery
  exemption + BOOT_COMPLETED restart, #104 network-change reconnect,
  #105 leak-rotation one-tap + kill switch.
- Epic 7 (#106) only with Michael's go-ahead per step: smoke script (#107),
  move ngrok dev domain (#108), SSH to Termux/NixOS (#109), website/app HTTP
  routes (#110), own-domain DNS TXT/CNAME/zrok/Tailscale/proxy fallback
  (#111).

## Blockers / open
- Epic 7 migration/rollout waits for Michael's explicit go-ahead; never
  start ngrok or move the dev domain without him. SSE flushing through ngrok
  is unverified.
- Embedded ngrok-java spike (#72, decision 0071) closed with evidence:
  1.2.1 loads on the phone Termux JVM but live session/listener/SSE and APK
  packaging remain unverified. External ngrok agent in Termux (#73, decision
  0072) is the current control-plane path/fallback.
- HealthProbe SPI (#194, decision 0068) is wired into production tunnel
  checks through `HealthProbeTunnelProbe`, `BuiltInHealthProbes` and
  `TunnelHealthStrategies` (#254, decision 0095); `HttpTunnelHealthProbe`
  remains tested compatibility code only.
- SSH data plane: bore.pub DNS dead (2026-12-18 REFUSED); #61 repurposed to
  Tailscale serve + zrok; `ssh-proxy` (#97, decision 0090) covers direct TCP
  candidates with pinned host keys; no single remote SSH provider replacement
  is chosen yet.
- ICM structural findings tracked as follow-up issues: duplicate decision
  record numbers across `docs/decisions/` (#252) and missing `CONTEXT.md`
  contracts for working folders beyond the decisions/log shelves (#251).
- Parallel driving: up to 3 freebuff sessions, one worktree per issue; check
  open PRs before allocating the next decision number to avoid collisions.
