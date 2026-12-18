> Archived 2026-12-18. Superseded by GitHub issues; kept for history.

# Task split — epics → milestones → small tasks

Rules for the implementer (DeepSeek via freebuff):

- One GitHub issue per epic, milestone, and task. Milestones are sub-issues
  of their epic, tasks are sub-issues of their milestone. Mark the issue you
  are working on via the status field.
- **One task at a time, in order.** A task is deliberately small: usually one
  file or one behavior. Do not start the next task until the current task's
  "Verify" passes, tests are green, and the commit is pushed.
- Commit message: `task(<issue#>): <short summary>`. Close the issue with a
  comment quoting the verify output.
- **Clean code** (docs/CLEAN_CODE.md, after Robert C. Martin): meaningful
  names, small single-purpose functions/classes, no duplication, comments
  explain why, explicit error handling, Boy Scout rule. Review criterion
  for every PR.
- **Test-driven, red → green, inside each PR.** First write the test for the
  task's behavior and run it: it must fail for the right reason (quote the red
  output). Commit the test (`test(<scope>): … (#<issue>)`), then implement
  until green and commit the implementation. PR body quotes both the red and
  green runs. Core logic is tested on the JVM (`./test.sh`); Android/UI parts
  get an adb smoke verify (install, launch, dumpsys/curl) quoted the same way.
  A task with no testable behavior (docs, tooling install) says so in the PR.
- If a task is blocked (missing binary, SDK, permission), comment the exact
  error on the issue, then move to the next task that is not blocked by it.
  Never silently skip.
- Record every choice you make in docs/DECISIONS.md in the same commit.

## Epic 1 — Directory core (Android app)

### M1.1 Scaffold + CI
- [ ] T1.1.1 Report environment: `adb devices`, `gh auth status`, java/
      gradle/kotlin/go/python versions, Android SDK presence → comment on
      issue + DECISIONS.md. Verify: comment exists with real output.
- [ ] T1.1.2 Create Java Android project skeleton (no Gradle/Kotlin):
      vendor termux-apkbuild (`bin/apkbuild-vendor`), `app/AndroidManifest.xml`
      (package `dev.mbanucu.phonerouter`, minSdk 26, targetSdk 35),
      `app/src`, `app/res`, `build.sh` calling apkbuild. Verify:
      `bin/apkbuild doctor` output + file list.
- [ ] T1.1.3 Minimal `MainActivity` showing "phone-router" text.
      Verify: builds locally or in CI.
- [ ] T1.1.4 GitHub Actions workflow: build debug APK, upload artifact.
      Verify: workflow run green, APK artifact present.
- [ ] T1.1.5 JVM unit-test harness (plain javac/java, Android-free core
      packages, no JUnit dependency) + CI job running it, one trivial test.
      Verify: green run.
- [ ] T1.1.6 `adb install` CI APK on phone, launch activity.
      Verify: `adb shell pidof dev.mbanucu.phonerouter` non-empty.

### M1.2 Foreground service + embedded server
- [ ] T1.2.1 HTTP/1.1 server core (ServerSocket, thread per connection,
      request parse, response write) in Android-free package, zero deps.
      Verify: JVM test serves a fixed response to a socket client.
- [ ] T1.2.2 `RouterService` foreground service (`specialUse`), persistent
      notification with Stop action. Verify: notification visible via
      `adb shell dumpsys notification`.
- [ ] T1.2.3 Start/Stop buttons in MainActivity wired to the service.
      Verify: start → service running in `dumpsys activity services`.
- [ ] T1.2.4 HTTP server inside service, port from settings (default 8787),
      bind loopback. Verify: `adb forward tcp:8787 tcp:8787` + curl gets a
      response.
- [ ] T1.2.5 `GET /_health` → `{"ok":true,"version":...}`.
      Verify: curl output quoted on issue.
- [ ] T1.2.6 Bind-address setting (loopback / LAN / hotspot) applied on
      restart. Verify: curl from laptop over LAN when set to LAN.

### M1.3 Registry + persistence
- [ ] T1.3.1 Data classes: `Route`, `Endpoint`, `Candidate`, `Gadget`
      exactly per BRIEF schema + enums. Verify: compiles + serialization test.
- [ ] T1.3.2 SQLite schema + DAO for routes. Verify: DAO unit test CRUD.
- [ ] T1.3.3 DAO for endpoints with generation counter; flip = atomic
      transaction. Verify: unit test flip increments generation.
- [ ] T1.3.4 Stale-generation registration rejected (fencing).
      Verify: unit test.
- [ ] T1.3.5 Admin API: `POST/GET/PUT/DELETE /_admin/routes` (token auth
      stub from M1.4 may land first if easier — note order in issue).
      Verify: curl CRUD round-trip.
- [ ] T1.3.6 Registry export JSON endpoint + import endpoint.
      Verify: export → delete route → import → route back.

### M1.4 Auth
- [ ] T1.4.1 Gadget token generation on device; store SHA-256 hash only.
      Verify: unit test hash ≠ token, verify() works.
- [ ] T1.4.2 Token auth middleware for `/_admin`, `/_resolve`, `/_agent`,
      `/_events`. Verify: curl without token → 401, with token → 200.
- [ ] T1.4.3 Revoke gadget token → its endpoints withdrawn.
      Verify: test or curl sequence quoted.
- [ ] T1.4.4 Directory login page + session cookie for browser redirects;
      unauthenticated learns nothing (404-style), public routes excepted.
      Verify: curl matrix quoted.
- [ ] T1.4.5 Rate limit directory/redirect (per-IP token bucket).
      Verify: burst curl → 429.

### M1.5 Resolution
- [ ] T1.5.1 `GET /_resolve/<service>` JSON (authorized; no local candidates
      for unauthorized). Verify: curl both ways.
- [ ] T1.5.2 Overlap response `{primary, fallback, retireAfter}`.
      Verify: unit test with two generations.
- [ ] T1.5.3 `GET /<service>` 302 redirect to tunnel endpoint.
      Verify: curl -i shows Location.
- [ ] T1.5.4 Deep-path mapping `/site/docs` → `<endpoint>/docs`.
      Verify: curl -i.
- [ ] T1.5.5 Audit log table + write on resolve/redirect/register.
      Verify: rows shown after curls.

## Epic 2 — Agent protocol, events, ACK handover

### M2.1 Agent WSS
- [ ] T2.1.1 `WSS /_agent` upgrade + token auth; echo ping/pong.
      Verify: script connects.
- [ ] T2.1.2 Manifest declare → admission check (phone-managed remote
      refused) → lease reply. Verify: script gets lease / refusal cases.
- [ ] T2.1.3 Register endpoint message → registry flip. Verify: resolve
      returns it.
- [ ] T2.1.4 Heartbeat + lease expiry withdraws endpoint.
      Verify: stop heartbeat → resolve 404 after expiry.
- [ ] T2.1.5 Reconnect re-register + generation reconciliation (no mass
      rotation). Verify: script reconnects, generation sane.

### M2.2 Events
- [ ] T2.2.1 `WSS /_events` subscribe with per-service ACL.
      Verify: unauthorized service subscription refused.
- [ ] T2.2.2 Snapshot on subscribe. Verify: script receives snapshot first.
- [ ] T2.2.3 Push `endpoint.changed` on flip. Verify: script receives it.
- [ ] T2.2.4 Replay log table + `since` resume. Verify: disconnect, flip,
      reconnect → missed event replayed.
- [ ] T2.2.5 Snapshot fallback beyond replay window. Verify: unit test.
- [ ] T2.2.6 SSE variant with short-lived ticket. Verify: curl stream shows
      event.

### M2.3 Commands + ACK handover
- [ ] T2.3.1 Phone→owner command channel (`rotate-now`/`teardown`/`revoke`)
      with ACK + deadline. Verify: fake agent ACKs; no-ACK escalates.
- [ ] T2.3.2 Handover state machine (pure Kotlin, no I/O): required-set
      snapshot, ACK collection, deadline, drain grace. Verify: unit tests
      all-ack / deadline / offline-at-start / mid-joiner / leak-skip.
- [ ] T2.3.3 Wire state machine to events + registry flip/retire.
      Verify: scripted two-subscriber handover quoted.
- [ ] T2.3.4 Per-service handoverMode (ack-barrier/overlap-timer/immediate).
      Verify: unit tests per mode.

### M2.4 Webhooks
- [ ] T2.4.1 HMAC-signed event POST + timestamp. Verify: receiver test
      double validates signature.
- [ ] T2.4.2 Retry cap + backoff + SSRF guard. Verify: unit tests.

## Epic 3 — Tunnel pool + supervision

### M3.1 Provider runners (phone-local only)
- [ ] T3.1.1 Process-runner abstraction: spawn, capture output, parse
      endpoint, kill, restart-on-death, binary-missing state.
      Verify: unit test with fake process script.
- [ ] T3.1.2 cloudflared runner + `*.trycloudflare.com` parser.
      Verify: live endpoint for dummy service, or proven binary absence +
      install path documented.
- [ ] T3.1.3 bore runner + `bore.pub:<port>` parser. Verify: same bar.
- [ ] T3.1.4 Pinggy ssh -R runner (HTTP + TCP) + parser. Verify: same bar.
- [ ] T3.1.5 localhost.run + Serveo ssh -R runners. Verify: same bar.
- [ ] T3.1.6 Phone-managed service config in admin API → supervisor starts
      tunnel → endpoint registered. Verify: resolve returns live endpoint.

### M3.2 Rotation + failover
- [ ] T3.2.1 Provider lifetime table + acquire-time formula
      max(T−5 min, 80–90%). Verify: unit tests.
- [ ] T3.2.2 Through-tunnel health check before flip. Verify: unhealthy new
      endpoint never becomes primary (test).
- [ ] T3.2.3 Rotation loop: acquire → dual-serve → flip → handover → retire.
      Verify: forced 2-minute lifetime, zero failed resolves in loop script.
- [ ] T3.2.4 Failover to next provider on spawn failure/early death.
      Verify: kill tunnel process → new endpoint, same stable name.
- [ ] T3.2.5 Supervised mode: phone sends provider order + deadline, agent
      executes (uses Epic 5 agent; stub acceptable first). Verify: script.

### M3.3 ngrok control plane
- [ ] T3.3.1 Spike ngrok-java on phone (30 min box); evidence → DECISIONS.md.
- [ ] T3.3.2 External ngrok agent path: script + docs to forward dev domain
      → directory port from Termux; base URL config. Verify: script dry-run /
      config validated WITHOUT moving the live domain.

## Epic 4 — Local shortcuts

### M4.1 Candidate publisher
- [ ] T4.1.1 Enumerate interfaces (hotspot/Wi-Fi/USB) + addresses, log them.
      Verify: log quoted with hotspot on and off.
- [ ] T4.1.2 Publish candidates with TTL into endpoint record; withdraw +
      event on change. Verify: resolve output before/after hotspot toggle.
- [ ] T4.1.3 Agent-registered LAN/overlay candidates stored + returned.
      Verify: fake agent registration → resolve shows them.

### M4.2 LAN door + bootstrap
- [ ] T4.2.1 TCP forwarder bound to hotspot/LAN address only → loopback
      upstream, only while network up. Verify: laptop on hotspot reaches
      loopback dummy service; forwarder gone when hotspot off.
- [ ] T4.2.2 Directory served on hotspot address. Verify: curl via hotspot IP.
- [ ] T4.2.3 mDNS `_phone-router._tcp` advertisement. Verify: `avahi-browse`
      or equivalent output.

### M4.3 Modes + ACL
- [ ] T4.3.1 shortcutMode auto/never/local-only enforced in resolve.
      Verify: unit tests.
- [ ] T4.3.2 No private addresses to unauthorized callers. Verify: test.

## Epic 5 — Gadget agent + resolver helpers

### M5.1 Agent
- [ ] T5.1.1 Choose agent language (Go preferred if present, else Python);
      record in DECISIONS.md; skeleton + config file parsing. Verify: runs,
      prints config.
- [ ] T5.1.2 WSS connect to `/_agent`, declare manifest, get lease.
      Verify: against phone app on LAN.
- [ ] T5.1.3 Spawn tunnel client per config, register endpoint.
      Verify: resolve returns agent's endpoint.
- [ ] T5.1.4 Heartbeat, rotate on deadline/order, teardown on revoke.
      Verify: forced rotation observed.
- [ ] T5.1.5 Phone-unreachable behavior: keep serving, rotate on last
      policy, re-register on reconnect. Verify: kill app, agent survives,
      restart app, re-registered.

### M5.2 Resolver
- [ ] T5.2.1 `resolve <service>` CLI: lookup + print candidates.
      Verify: output quoted.
- [ ] T5.2.2 Candidate probing best-first with timeouts + negative cache.
      Verify: local candidate chosen on hotspot, tunnel chosen off it.
- [ ] T5.2.3 Subscriber daemon + cache file + handover ACK when applied.
      Verify: rotation → cache updated → ACK seen in app log.
- [ ] T5.2.4 SSH ProxyCommand example + docs (pinned host key).
      Verify: ssh to dummy sshd via tunnel and via hotspot candidate.

## Epic 6 — Admin UI, lifecycle, hardening
- [ ] T6.1 Service list UI (name, endpoint, generation, countdown).
- [ ] T6.2 Add/edit route UI + 5 templates as presets (never seeded).
- [ ] T6.3 Token management UI (create/revoke per gadget).
- [ ] T6.4 Quota meter + audit log viewer/export.
- [ ] T6.5 Battery-exemption request + status; BOOT_COMPLETED restart.
- [ ] T6.6 Network-change reconnect with backoff+jitter.
- [ ] T6.7 Leak-rotation one-tap; kill switch stops directory + signals
      agents to tear down.
- Each: Verify by screenshot description / adb dumpsys / log quote on issue.

## Epic 7 — Migration + rollout (Michael's go-ahead per step)
- [ ] T7.1 Smoke script: register → resolve → redirect → rotate → ACK →
      retire on loopback/LAN dummy service. Verify: script green.
- [ ] T7.2 Move ngrok dev domain to phone directory; herdr via Cloudflare
      Quick redirect. Verify: herdr reachable, quota meter near-zero.
- [ ] T7.3 Add SSH→Termux, then SSH→NixOS (bore), one at a time.
- [ ] T7.4 Add website + phone-app HTTP routes.
- [ ] T7.5 Later: own-domain DNS TXT/CNAME, zrok/Tailscale, proxy fallback
      (default off, own budget).
