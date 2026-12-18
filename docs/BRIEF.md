# Implementation brief — phone-router

You are freebuff running on Michael's phone (Termux). Implement this repo.
Work issue by issue (see GitHub issues). `main` is protected —
PRs only, Conventional Commits only (CI-enforced on PR title + commits,
squash merge with PR title as subject): branch `task/<issue#>-<slug>`,
commit `<type>(<scope>): <summary> (#<issue#>)`, push branch, open PR with
`Closes #<issue#>` + verify output, stop; Muse reviews and merges. Do not ask
questions mid-build: make the smallest sensible choice, record it in
docs/DECISIONS.md, and continue. Muse reviews the pushed code.

Environment facts: `adb` and `gh` (authenticated as MBanucu) are available.
First inspect the environment (`adb devices`, `gh auth status`, java/kotlin/
gradle/go/python versions, existing ~/projects) and adapt. If an Android SDK
is missing locally, add a GitHub Actions workflow that builds the APK and use
`adb install` with the CI artifact (or install the SDK via Termux packages if
that is faster). Never commit secrets, tokens, or the ngrok authtoken; tokens
are generated on-device at runtime.

## Architecture in one paragraph

Android foreground-service app on the phone = directory core. Stable ngrok dev
domain is control plane only: `GET /<service>` (302 redirect for browsers),
`GET /_resolve/<service>` (JSON for programs), `WSS /_agent` (gadget agents),
`WSS|SSE /_events` (subscribers), `/_admin` (phone-local admin). Gadgets spawn
ephemeral tunnels next to their services and register endpoints; clients
connect directly to the tunnel endpoint, bypassing ngrok quota. Local
shortcuts: resolution returns ranked candidates (loopback, hotspot/LAN, USB,
overlay, tunnel, proxy fallback) and authorized clients probe best-first.

## Registry model

Route fields (from the design space schema): `name`, `provider`
(phone-apps|termux|nixos|Muse), `protocol`
(website|http-api|websocket|ssh|tcp), `publicPath` (starts with `/`),
`upstream`, `auth` (gateway-login|per-service-token|service-own-auth|public),
`status` (draft|active|paused), `tunnelProvider`
(auto|cloudflare-quick|pinggy|localhost-run|serveo|bore|zrok|
tailscale-funnel|ngrok-direct), `resolution`
(redirect|directory|dns-cname|dns-txt|proxy-fallback), `tunnelOwner`
(supervised|service|phone), `updateMode` (push-pull|pull-only|push-webhook),
`handoverMode` (ack-barrier|overlap-timer|immediate), `shortcutMode`
(auto|never|local-only), `notes`.

Endpoint record: `{service, gadget, provider, tunnelOwner, endpoint,
generation, issuedAt, expiresAt, health, leaseExpiresAt, fallback,
candidates:[{kind,address,ttl,expiresAt}]}`. Lookups return it minus internals,
and minus local candidates for unauthorized callers. During overlap, lookup
may return `{primary, fallback, retireAfter}`.

Five route templates exist in the design (herdr via ttyd, SSH→NixOS via bore,
SSH→Termux via Pinggy, website via Cloudflare Quick, phone-app HTTP via
directory JSON). Offer them in the admin UI as presets; never seed them.

## Protocols

- **Agent** (`WSS /_agent`, per-gadget token): agent declares manifest
  `{service, tunnelOwner, prefer[], constraints, upstream}`; phone admits
  against policy + locality (phone-managed remote upstream is refused) and
  issues lease `{leaseId, generation, rotateBy}` or refuses. Owner spawns
  tunnel, registers `{service, provider, endpoint, expiresAt, candidates[]}`.
  Heartbeat + health inside the WSS. Phone may order `rotate-now`,
  `teardown`, `revoke`; commands need ACKs with deadlines.
- **Events** (`WSS /_events`, SSE read-only variant): subscribe
  `{services[], since:{svc:generation}}` → snapshot first, then
  `endpoint.prepared` / `endpoint.changed` / `endpoint.retired` /
  `service.offline`. Payload: `{type, service, generation, endpoint, provider,
  issuedAt, expiresAt, reason: rotation|failover|leak|revoke, seq}` plus
  `ackRequired`/`ackDeadline`/`handoverId` during ACK handover, and
  `candidates[]` when shortcuts change. At-least-once; apply iff generation
  newer (fencing). Bounded replay log (last ~1000 events / 24 h, SQLite);
  beyond it, snapshot. Subscriptions authorized per service — an endpoint is
  a capability, never broadcast the whole registry.
- **ACK handover**: acquire new tunnel at max(T−5 min, 80–90% lifetime),
  health-check through it, dual-serve, flip directory primary, push
  `endpoint.changed` with `ackRequired`. Required set = snapshot at start of
  connected ACK-capable subscribers (agents, resolver daemons, local
  subscribers, webhook 2xx); browsers/pull-only never block; mid-handover
  joiners get the new snapshot and are not added; offline-at-start excluded.
  ACK means *applied*, and reports `activeSessionsOnOld`. Retire old on last
  ACK + short drain grace, or at ackDeadline (~T−1 min), whichever first;
  log missing ACKers. Leak/revoke skips the barrier (immediate retire).
- **Ownership rules**: exactly one owner per generation, generation =
  fencing token, stale-owner registrations rejected not merged; lease expiry
  withdraws the endpoint even if the tunnel is still up; ownership handover
  is make-before-break like rotation; phone offline ≠ service offline
  (tunnels keep carrying traffic, agents re-register and phone reconciles
  generations on reconnect, no mass rotation).
- **Resolution**: redirect maps deep paths (`/site/docs` → `<endpoint>/docs`);
  directory JSON for SSH/TCP/API/WS (helpers cache TTL=min(expiresAt,60 s),
  re-resolve once on connect failure). DNS CNAME/TXT and proxy fallback are
  later milestones, proxy fallback default-off with its own budget.
- **Local shortcuts**: phone enumerates interfaces (hotspot AP, Wi-Fi, USB
  tethering) and publishes candidates with short TTL; withdraw + event on
  interface/subnet change (Android randomizes the hotspot subnet — never
  hardcode 192.168.43.1). LAN door preference: router forwarder bound to the
  hotspot address only → loopback upstream; else service binds the interface;
  `0.0.0.0` only as deliberate per-service choice. Offline bootstrap: DHCP
  gateway = phone, directory also served on hotspot address, mDNS
  `_phone-router._tcp` as unauthenticated hint to the authenticated local
  directory. Browsers stay on the tunnel path (Local Network Access + TLS).

## Tunnel providers (free terms; one tunnel per service; failover, not evasion)

- Cloudflare Quick: `cloudflared tunnel --url …`, random
  `*.trycloudflare.com`, HTTP+WS, no SSE, no account. Primary for HTTP/ttyd.
- bore.pub: raw TCP `bore.pub:<port>`, no expiry. Primary for SSH.
- Pinggy: SSH `-R`, HTTP/TCP, 60 min free lifetime, browser screening page.
- localhost.run / Serveo: SSH `-R` HTTP failover (Serveo anon 10 min).
- zrok / Tailscale Funnel: later, account-based, reserved/stable names.
- ngrok: directory/control only; proxy fallback explicit opt-in.

Phone-managed supervision spawns/parses/restarts tunnel clients for
phone-local services only (cloudflared / ssh -R / bore if binaries exist;
pluggable process runner, graceful "binary missing" state). Supervised mode:
phone sets provider order, rotation deadline, failover; gadget agent executes.

## Android app

Foreground service + persistent notification (services up, next rotation,
kill switch), `specialUse` type, battery-exemption request + status,
BOOT_COMPLETED restart, reconnect with backoff+jitter on network change.
Admin UI: services/endpoints/generations/countdowns, token management
(per-gadget, revocable, hashed at rest), quota meter (lookups+redirects;
fast burn = something is proxying), audit log (who resolved what, when,
generation; register/rotate events) exportable, registry export/import JSON.
Rate-limit directory + redirect. Directory login for browser redirects;
unauthenticated callers learn nothing (not even existence), public routes
excepted.

## Gadget agent + helpers (separate directory in repo)

Agent for NixOS laptop / Muse machine / Termux: holds WSS to `/_agent`,
spawns tunnel clients per service config, registers, heartbeats, rotates on
deadline or phone order, tears down on revoke, keeps serving + rotates on
last policy while phone unreachable. Resolver helper: `resolve <service>`
CLI printing best candidate after probing (loopback→LAN→overlay→tunnel,
~300 ms–1 s timeouts, negative-cache briefly), SSH `ProxyCommand` example,
subscriber daemon maintaining a cache file for launchers; pull fallback if
daemon/phone down; never trust cache past `expiresAt`.

## Test-driven development

Red → green inside every PR: failing test first (red output quoted in the PR
body), test commit, then implementation until green. JVM tests for core
logic, adb smoke verifies for Android/UI behavior.

## Acceptance criteria per milestone are in GitHub issues (old list archived in docs/_archive/). Global bar

- Builds in CI; APK installs via adb on the phone; app survives Doze/reboot
  as far as testable; smoke test script exercises register → resolve →
  redirect → endpoint.changed → ACK → retire against a dummy service on
  loopback/LAN before any public endpoint moves.
- Unit tests for generation fencing, lease expiry, ACK barrier (all-ack,
  deadline, offline subscriber), candidate ranking/withdrawal, auth ACLs.
- No secrets in repo; no unauthenticated endpoint/candidate disclosure;
  provider terms respected.
- Do NOT move the ngrok dev domain or disturb the running herdr setup until
  the migration milestone; that step needs Michael's go-ahead in chat.
