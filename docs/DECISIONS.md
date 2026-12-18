# Decisions

The design space had 10 open decision-log entries (0/10 chosen) when
implementation started on 2026-12-18. Michael directed implementation of the
space's proposals, so the space's **recommended option** is adopted for each,
recorded here so any of them can be flipped deliberately later.

| # | Decision | Adopted (recommended) | Alternatives |
|---|----------|----------------------|--------------|
| 1 | Tunnel-pool owner | **Both, per service**: service declares `tunnelOwner` (`supervised` default / `service` / `phone`), phone arbitrates admission, leases, fencing. Phone-managed only for phone-local services. | Phone-central; service-autonomous |
| 2 | Endpoint updates | **Push + snapshot**: WSS/SSE push, snapshot on (re)subscribe, bounded replay, pull fallback. Per-service `updateMode` may still be pull-only/webhook. | Pull-only; push-only |
| 3 | Handover policy | **ACK barrier with deadline**: dual-serve, retire old endpoint after all required subscribers ACK *or* ~1 min before hard expiry. Browsers/pull-only never block. Per-service overlap-timer/immediate allowed; leak/revoke skips barrier. | Fixed overlap; wait-forever; immediate flip |
| 4 | Local shortcuts | **Ranked candidate list, client probes**: loopback → hotspot/LAN → USB tethering → overlay → ephemeral tunnel → proxy fallback. Authorized clients only. Per-service `shortcutMode` auto/never/local-only. | Directory decides from source IP; mDNS-only; no shortcuts |
| 5 | Resolution mode | **Redirect + directory**: browsers get 302 to the ephemeral origin; programs get JSON from `/_resolve/<service>`. | Own-domain DNS; redirect-only |
| 6 | HTTP tunnel provider | **Cloudflare Quick** primary (no account, no published monthly quota, HTTP+WS, no SSE); Pinggy/localhost.run/Serveo/zrok as failover. | zrok; SSH providers |
| 7 | SSH data plane | **bore.pub** primary (raw TCP, no expiry, SSH encrypts); Pinggy TCP failover. Keys only, pinned host key. | Pinggy TCP; WS-wrap proxy fallback |
| 8 | Control plane | **One long-lived WSS per gadget** via ngrok (`/_agent`, `/_events`) + lookup GETs. No polling (30 s polling ≈ 86k req/mo alone). | DNS TXT publish; polling HTTPS |
| 9 | Auth model | **Per-gadget tokens + directory login + service's own auth** (ttyd password, SSH keys). Unauthenticated callers learn nothing, not even service existence (public-redirect routes excepted). Revoking a gadget token withdraws its endpoints. | Capability URLs; provider gates |
| 10 | Stable name | **Existing ngrok dev domain** for now, base URL as configuration (not code) so an own domain can replace it later. | Own domain; both |

## Implementation choices to settle during the build (record outcome here)

- **Embedded ngrok termination**: ngrok-java is alpha. Spike it briefly; if it
  is not solid on the phone, the directory server binds a configurable port
  (loopback + LAN) and an external ngrok agent (Termux) forwards the dev
  domain to it. Do not block the MVP on the alpha SDK. Record evidence.
- **Rotation timing**: reconcile the space's constants into one formula per
  provider lifetime: acquire replacement at max(T−5 min, 80–90% of lifetime),
  health-check through the tunnel, flip, ACK deadline T−1 min.
- **App stack — DECIDED 2026-12-18 from phone probe** (Blackview XPLORE 2,
  Android 15/SDK 35, arm64, 8 cores, ~16 GB RAM, 753 GB free; Termux 0.118.3,
  OpenJDK 21, Gradle 9.9.2 present but unused, Go 1.27, cloudflared 2026.12.0,
  SDK at `~/android-sdk`, adb to self at 127.0.0.1:5555; no kotlinc/bore/
  ngrok): **plain Java 17, zero external dependencies, Gradle-free build via
  MBanucu/termux-apkbuild vendored into the repo** (`bin/apkbuild-vendor`),
  same build script on phone and in CI. Foreground service (`specialUse`),
  in-repo HTTP/1.1 + WebSocket (RFC 6455) + SSE server written as small
  testable pieces, `org.json` and SQLite from Android itself. Core logic in
  Android-free packages so unit tests run on a plain JVM (Termux + CI)
  without an emulator. Rationale: the apkbuild path already works offline on
  this phone; Kotlin/AGP would add download-and-version friction for no gain
  at this size, and Java is more predictable for the DeepSeek implementer in
  small tasks.
- **Skeleton vendoring — T1.1.2 (2026-12-18)**: the local
  `~/projects/termux-apkbuild` working tree was one commit behind its remote
  and did not have `bin/apkbuild-vendor`; it was taken from tag `v1.2.1`
  (`origin/main`) and run with the repo root as target, so this repo carries
  `bin/apkbuild`, `lib/apkbuild.sh`, `VERSION` and `SHA256SUMS` verbatim.
  `build.sh` calls `bin/apkbuild apk` and writes `out/phone-router.apk`
  (`out/` is ignored). A minimal `MainActivity` and `strings.xml` are
  included in the skeleton so the one APK build proves the full pipeline;
  T1.1.3 can verify and close the existing activity.
- **Phone dev tools — T1.1.7 (2026-12-18)**: Michael authorized tool
  installation. Installed with `pkg update` + `pkg install` (Termux
  packages): `jq` 1.8.2, `sqlite` 3.55.0 (`sqlite3`), `fd` 10.5.2,
  `websocat` 1.14.2, `bore` 0.6.0 (`bore-cli`). Already present: `rg`
  (ripgrep) 15.2.0. `ngrok` 3.39.16 installed from the official arm64
  tarball to `$PREFIX/bin/ngrok`; it was not started and no tunnel or
  domain was changed. Existing tools checked unaffected: OpenJDK 21.0.13,
  Go 1.27.4, cloudflared 2026.12.0, adb 1.0.41, gh 2.104.0.
- **CI workflow — T1.1.4 (2026-12-18)**: `.github/workflows/build.yml` runs
  on push to `main` and on pull requests. It uses JDK 17 (Temurin) and the
  runner's preinstalled Android SDK plus `sdkmanager` for
  `platforms;android-35` and `build-tools;35.0.0` (same approach as
  termux-apkbuild's smoke workflow, because `android-actions/setup-android`
  fails on the runner's cmdline-tools 16), runs `bin/apkbuild doctor` and
  `./build.sh`, and uploads `out/phone-router.apk` as artifact
  `phone-router-apk` with `actions/upload-artifact@v7`.
- **JVM test harness — T1.1.5 (2026-12-18)**: Android-free core classes live
  under `app/src/dev/mbanucu/phonerouter/core/`; Android-dependent classes such
  as `MainActivity` stay outside that package. Tests live under `test/` in the
  same Android-free package and use plain `javac`/`java` with no JUnit or
  external dependency; each `*Test.java` has a `main` that throws
  `AssertionError` on failure. `test.sh` compiles core sources and tests with
  `--release 17`, runs each test class, and exits non-zero on failure. CI runs
  `./test.sh` in a `test` job in `.github/workflows/build.yml`.
- **Install script — T1.1.6 (2026-12-18)**: `install.sh` runs `./build.sh`,
  installs `out/phone-router.apk` with `adb -s "$device" install -r`, starts
  `dev.mbanucu.phonerouter/.MainActivity` with `am start`, and checks
  `pidof dev.mbanucu.phonerouter`. The device defaults to `127.0.0.1:5555`
  (the phone's wireless adb endpoint) and can be overridden with
  `ANDROID_SERIAL`.
- **HTTP server core — T1.2.1 (2026-12-18)**: in-repo HTTP/1.1 server in
  `dev.mbanucu.phonerouter.core.http` with zero dependencies: `ServerSocket`,
  thread per connection, `Request`/`Response`/`HttpServer.Handler`, and an
  internal parser for request line, headers and `Content-Length` body. For now
  every response is `Connection: close`, with limits of 16 KiB request
  headers, 1 MiB request bodies and a 5 s socket timeout.
- **RouterService foreground service — T1.2.2 (2026-12-18)**: `RouterService`
  runs with manifest type `specialUse` (`FOREGROUND_SERVICE` +
  `FOREGROUND_SERVICE_SPECIAL_USE` permissions, special-use subtype property)
  and posts an ongoing low-importance notification on channel
  `phone_router_service` with a `Stop` action. Start is any non-stop intent
  (`ACTION_START` or a plain service start); `ACTION_STOP` removes the
  foreground notification and stops the service. Android-free state and
  notification text live in `core.ServiceState` and are tested on the JVM.
  `MainActivity` requests `POST_NOTIFICATIONS` on Android 13+, while the
  notification itself is still posted if the permission is denied. Since the
  service is not exported (adb shell cannot start it directly), `MainActivity`
  starts it with `ACTION_START` on launch; T1.2.3 adds the Start/Stop buttons.
- **Start/Stop UI — T1.2.3 (2026-12-18)**: `MainActivity` shows the service
  status text and Start/Stop buttons driven by `ServiceState.startEnabled()`
  and `stopEnabled()`. `RouterService` keeps one process-wide `ServiceState`
  and exposes `isRunning()`; the activity refreshes on `onResume()` and shortly
  after each button action. It keeps the automatic service start on launch.
  Start sends `ACTION_START` via `startForegroundService`, Stop sends
  `ACTION_STOP` via `startService`. A no-action-bar theme plus system-bar
  insets keep the controls above system UI under targetSdk 35 edge-to-edge.
- **HTTP server in service — T1.2.4 (2026-12-18)**: `RouterService` starts an
  `HttpServer` bound to loopback on the port from SharedPreferences
  (`settings` / `server_port`, default 8787; invalid stored values fall back
  to 8787 via `core.ServerSettings`). The server starts and stops with the
  service, is idempotent on repeated starts, and uses `core.RouterHandler`,
  which returns 404 text for unknown paths until routes and `/_health` land.
  The manifest declares `INTERNET` because Android blocks even loopback
  sockets without it (`EPERM`). The bind address is explicit IPv4
  `127.0.0.1` because Android's `getLoopbackAddress()` returns IPv6 `::1`,
  which `adb forward` does not reach.
- **Health endpoint — T1.2.5 (2026-12-18)**: `GET /_health` returns
  `application/json; charset=utf-8` with `{"ok":true,"version":"1.0"}`;
  the version comes from `core.AppInfo.VERSION` (matching the manifest and
  build versionName `1.0`). Other methods and unknown paths still return
  404 text.
- **Bind-address setting — T1.2.6 (2026-12-18)**: `core.ServerSettings`
  parses the stored string `bind_mode` in the `settings` SharedPreferences
  (`loopback` default, `lan`, `hotspot`; null or invalid values fall back to
  `loopback`). `loopback` binds `127.0.0.1`; `lan` and `hotspot` bind
  `0.0.0.0` for now, with interface-specific binding deferred to Epic 4.
  `RouterService` reads the mode when it starts the HTTP server, so a restart
  applies a changed setting. The debug APK manifest sets
  `android:debuggable="true"` so `adb run-as` can set the preference for
  on-device verification; remove it for release builds.
- **Registry data classes — T1.3.1 (2026-12-18)**: `core.registry` holds
  records `Route`, `Endpoint`, `Candidate`, `Gadget` and their enums, with
  wire values exactly as the BRIEF lists them (including `Provider.MUSE` →
  `"Muse"`). Serialization uses a small zero-dependency JSON reader/writer in
  `core.json` instead of `org.json`, so the codec also runs on the plain JVM in
  tests; records expose `toJson()`/`fromJson(String)` and omit absent optional
  fields (`fallback`, `tokenHash`). Timestamps (`issuedAt`, `expiresAt`,
  `leaseExpiresAt`, candidate `expiresAt`) are epoch milliseconds; candidate
  `ttl` is seconds. Choices the BRIEF left open: `EndpointHealth` is
  `healthy|unhealthy|unknown`; `Endpoint.fallback` is an optional previous
  endpoint address; `Gadget` is `{name, provider, tokenHash?}` (hash stays
  absent until M1.4); candidate kinds are
  `loopback|lan|hotspot|usb|overlay|tunnel|proxy-fallback`. Construction
  validates at the boundary: blank text, `publicPath` without leading `/`,
  `generation < 1`, `expiresAt <= issuedAt`, and unknown wire values fail
  fast with a clear message.
- **SQLite route DAO — T1.3.2 (2026-12-18)**: core stays Android-free via a
  small `core.sql.SqlDatabase` port (`execute`/`query` with named text
  columns) and `RegistrySchema` DDL; `SqliteRouteDao` lives in `core.registry`
  and maps `Route` fields to snake_case columns, storing enum wire values as
  text. Schema: `routes` table with `name` primary key and `public_path`
  UNIQUE, all columns NOT NULL. Android binds the port in `db.RegistryDatabase`
  (`registry.db`, version 1, no migration yet) and `db.AndroidSqlDatabase`.
  JVM tests use a test-only `SqliteCliDatabase` over the `sqlite3` CLI
  (present on the phone and CI) so CRUD tests hit real SQLite without a Java
  dependency.
- **Endpoint DAO + generation flipping — T1.3.3 (2026-12-18)**:
  `core.sql.SqlDatabase` gains `transaction(Supplier<T>)` (Android adapter
  uses `beginTransaction`/`setTransactionSuccessful`/`endTransaction`;
  the JVM test adapter keeps one sqlite3 CLI process alive for the
  transaction). `RegistrySchema` adds the `endpoints` table, one row per
  service (`service` primary key), storing `generation` and millisecond
  timestamps as INTEGER, enum wire values as text, `fallback` as text
  with `''` for absent, and `candidates` as a zero-dependency JSON array
  column. `SqliteEndpointDao` exposes `findByService` and
  `flip(Endpoint)`: `flip` runs in one transaction, assigns the next
  generation for the service (current + 1, or 1 for a new service; the
  proposal's generation is ignored) and inserts or updates the row.
  `RegistryDatabase` goes to version 2; `onUpgrade` re-runs the idempotent
  `IF NOT EXISTS` schema, and the adapter exposes `endpoints()`.
- **Stale-generation fencing — T1.3.4 (2026-12-18)**: `SqliteEndpointDao.flip`
  checks the proposal generation against the stored generation inside the same
  transaction and rejects a lower (stale) generation with
  `StaleGenerationException` (an `IllegalStateException` naming both
  generations), leaving the stored endpoint and counter unchanged. Equal or
  newer proposals are accepted and the store still assigns current + 1 per
  T1.3.3; a new service starts at generation 1. Rationale: agents register with
  a lease generation, and an old owner must not overwrite a newer endpoint.
- **Admin routes API — T1.3.5 (2026-12-18)**: `core.admin.AdminRoutes`
  serves `GET /_admin/routes` (JSON array sorted by name) and
  `POST /_admin/routes` (create, 201), plus `GET|PUT|DELETE
  /_admin/routes/<name>` (read, replace, delete -> 204). Route JSON uses
  `Route.toJson()`/`fromJson`; invalid JSON or invalid route fields return
  400 with the validation message, duplicate name or `publicPath` return
  409, a missing route returns 404, and unsupported methods return 405 with
  `Allow: GET, POST, PUT, DELETE`. `SqliteRouteDao` gains
  `findByPublicPath` for the conflict checks. `RouterHandler` takes the
  route DAO and delegates non-health paths to `AdminRoutes`; `RouterService`
  owns the `RegistryDatabase` and closes it with the HTTP server. This task
  lands before the M1.4 token-auth middleware (T1.4.2, #23), so the admin
  endpoints have no token check yet and rely on the default loopback bind;
  token auth will wrap them in T1.4.2 as the issue allows.
- **Registry export/import — T1.3.6 (2026-12-18)**: `GET /_admin/export`
  returns `{"routes":[...],"endpoints":[...]}` with routes sorted by name
  and endpoints by service, each entry in its existing `toJson()` form.
  `POST /_admin/import` accepts the same document and upserts routes by name
  and endpoints by service in one transaction, returning the resulting export
  JSON. Import never deletes entries missing from the document, and keeps
  imported endpoint generations unchanged via `SqliteEndpointDao.restore`
  (administrative restore, not agent fencing). A `publicPath` owned by a
  different route returns 409; malformed or invalid JSON returns 400; other
  methods return 405. `RouterHandler` now takes the `SqlDatabase` port and
  builds both DAOs; `RegistryDatabase.database()` exposes it to
  `RouterService`. `Request.path()` centralizes query-string stripping for
  admin routing.

- **Gadget tokens — T1.4.1 (2026-12-18)**: `core.auth.GadgetToken`
  generates a 32-byte random token with `SecureRandom` (base64url without
  padding) and derives a lowercase hex SHA-256 hash; only `tokenHash()` is
  stored in `Gadget.tokenHash`, while `token()` is returned once to the
  caller. `GadgetToken.hash(token)` is a pure SHA-256 helper, and
  `verify(candidateToken, storedHash)` recomputes the digest and compares
  it with `MessageDigest.isEqual` (constant time). Blank token or stored
  hash fail fast with `IllegalArgumentException`.
- **Overlap response — T1.5.2 (2026-12-18)**: `core.resolution.OverlapResponse`
  is the lookup answer `{primary, fallback, retireAfter}` while two endpoint
  generations serve together. `OverlapResponse.between(first, second)` takes
  two endpoints of the same service with distinct generations, picks the higher
  generation as `primary`, the older one as `fallback`, and sets `retireAfter`
  to the older endpoint's `expiresAt` (epoch milliseconds). Primary and
  fallback serialize as endpoint address strings; mismatched services, equal
  generations and negative timestamps fail fast with `IllegalArgumentException`.

- **Token auth middleware — T1.4.2 (2026-12-18)**: `core.auth.TokenAuth`
  wraps the router handler and requires `Authorization: Bearer <token>`
  (scheme case-insensitive) on path prefixes `/_admin`, `/_resolve`,
  `/_agent`, `/_events` (the prefix itself or `/<rest>`; query strings
  ignored). Missing, malformed, or unknown tokens return `401 Unauthorized`
  with `WWW-Authenticate: Bearer` and the plain body `Unauthorized` without
  calling the delegate, so unauthenticated callers learn nothing about the
  route. `/_health` and paths outside those prefixes (future redirects and
  public routes) stay public. `core.auth.TokenVerifier` is the verification
  port; `RouterService` verifies the candidate with `GadgetToken.verify`
  against the SHA-256 hash stored in the `settings` SharedPreferences key
  `auth_token_hash` (`ServerSettings.AUTH_TOKEN_HASH_KEY`), and a missing or
  blank hash rejects all protected requests. Until the gadget token store and
  UI land, a hash is written on the debug device via `adb run-as` for smoke
  verification.
- **Gadget revocation — T1.4.3 (2026-12-18)**: `RegistrySchema` adds the
  `gadgets` table (`name` primary key, `provider`, `token_hash` stored as `''`
  when absent) and `SqliteGadgetDao` (`create`, `findByName`,
  `clearTokenHash`). `core.auth.GadgetRevocation.revoke(name)` runs in one
  transaction: it clears the stored token hash and deletes every endpoint
  owned by that gadget (`SqliteEndpointDao.withdrawByGadget`); an unknown
  gadget returns `Optional.empty`. Admin API `POST
  /_admin/gadgets/<name>/revoke` returns 200 with the revoked gadget JSON
  (tokenHash omitted), 404 when unknown, 405 with `Allow: POST` otherwise.
  `RegistryDatabase` goes to version 3 (additive `IF NOT EXISTS` upgrade).
  Withdrawing deletes the endpoint rows, so a later registration for the same
  service starts again at generation 1; acceptable now because the revoked
  token cannot re-authenticate, and a persistent generation counter can be
  added with lease expiry (T2.1.4) if needed. Shared admin response helpers
  (`core.admin.AdminResponses`) replace the third copy of the JSON and
  method-not-allowed builders in the admin handlers.
- **Resolve endpoint — T1.5.1 (2026-12-18)**: `core.resolution.ResolutionRoutes`
  serves `GET /_resolve/<service>` (query string ignored, other methods 405
  with `Allow: GET`, blank/missing/nested service name 404, unknown service
  404 `Not Found`). Authorized callers get JSON with `service`, `provider`,
  `endpoint`, `generation`, `issuedAt`, `expiresAt`, `health`, optional
  `fallback` and `candidates`; internal fields (`gadget`, `tunnelOwner`,
  `leaseExpiresAt`) are omitted. Authorization reuses the bearer token check:
  `BearerToken.from(request)` extracts `Authorization: Bearer <token>` and a
  `TokenVerifier` decides validity (same port and `settings` prefs hash
  `auth_token_hash` as T1.4.2). Unauthorized callers still get the endpoint
  shape but local candidates (`loopback`, `lan`, `hotspot`, `usb`, `overlay`,
  per `CandidateKind.isLocal()`) are removed; only `tunnel` and
  `proxy-fallback` remain. `RouterHandler(SqlDatabase)` defaults to a
  rejecting verifier (fail closed) and takes an optional `TokenVerifier`;
  `RouterService` passes the stored-hash check. T1.4.2 middleware still
  returns 401 before the handler when it is present.
- **Audit log — T1.5.5 (2026-12-18)**: `RegistrySchema` adds the
  append-only `audit_log` table (`id`, `occurred_at` epoch ms, `action`,
  `service`, `actor`, `generation`); `RegistryDatabase` goes to version 3.
  `core.audit.AuditAction` uses wire values `resolve`, `redirect`, `register`;
  `AuditEntry` validates its fields (`generation` 0 is allowed when a lookup
  has no endpoint yet) and serializes to camelCase JSON (`occurredAt`,
  `action`, `service`, `actor`, `generation`). `SqliteAuditDao` appends rows
  and lists them in append order. `SqliteEndpointDao.flip` records a
  `register` row inside the same transaction, with the stored generation and
  the endpoint's gadget as actor, so registration is audited atomically;
  administrative `restore` stays unaudited. The resolve handler (T1.5.1)
  records a `resolve` row with the socket peer (`Request.remoteAddress`) as
  actor and the endpoint generation; the redirect handler (T1.5.3) records
  `redirect` entries through `SqliteAuditDao` with the request peer address
  as actor and the endpoint generation. `GET /_admin/audit` lists rows as a JSON array
  (405 for other methods) and is covered by the `/_admin` bearer token
  middleware from T1.4.2.
- **Redirect route — T1.5.3 (2026-12-18)**: `core.resolution.RedirectRoutes`
  serves `GET /<service>` for one top-level path segment that does not start
  with `/_` (health, admin, and `/_resolve` keep their own handlers). It
  looks up the current endpoint by service in `SqliteEndpointDao` and returns
  `302 Found` with `Location` set to `endpoint.endpoint()`; a request query
  string is carried over to the `Location`. Unknown service returns `404 Not
  Found`; non-GET returns `405 Method Not Allowed` with `Allow: GET`. A
  successful redirect appends an `AuditEntry` with action `redirect`, actor
  = request peer address, service, and endpoint generation. The route stays
  public until directory login (T1.4.4) lands. Deep-path mapping
  (`/site/docs` → `<endpoint>/docs`) is left to T1.5.4, so nested paths
  return 404 for now. `Response.methodNotAllowed(allow)` centralizes the 405
  response builder shared by the resolution handlers and admin responses.
- **Deep-path redirect — T1.5.4 (2026-12-18)**: `RedirectRoutes` takes the
  first path segment as the service and appends the remaining path to the
  endpoint `Location` (`/herdr/docs/guide` → `https://one.example/docs/guide`),
  keeping the query string. `/herdr/` keeps the trailing slash. Internal
  `/_` paths and blank first segments are not handled. Unknown service, deep
  or not, returns 404; non-GET still returns 405 with `Allow: GET`. Audit and
  rate-limit behavior are unchanged.
- **Gadget agent language — DECIDED 2026-12-18**: **Go** (single binary for
  NixOS laptop / Muse machine / Termux; `coder/websocket` allowed as the one
  dependency, pinned in go.mod).
- **Rate limit directory/redirect — T1.4.5 (2026-12-18)**:
  `core.rate.TokenBucketRateLimiter` keeps one token bucket per client IP
  (default burst 10 tokens, refill 1 token/s; nano clock injectable for
  tests). `HttpServer` records `Request.remoteAddress()` from the socket
  peer; `RouterHandler` rate limits every path except `/_health` and
  `/_admin*` and returns `429 Too Many Requests` with `Retry-After` seconds
  when a bucket is empty. Admin stays exempt so internal CRUD does not burn
  the public budget; admin throttling belongs to later hardening. Behind the
  loopback ngrok agent every remote client currently shares socket peer
  `127.0.0.1`; trusted `X-Forwarded-For` parsing is deferred until the
  external proxy path lands (Epic 3/7). Buckets idle longer than 10 minutes
  are pruned once 1024 addresses are tracked.
- **Task list archive (2026-12-18)**: GitHub issues are the only task
  tracker. The old task split moved to `docs/_archive/`; the old path is a
  one-line pointer, and referrers (AGENTS.md, README, BRIEF, CLEAN_CODE,
  skills, wiki index) point at GitHub issues/archive.

- **Slim AGENTS.md — ICM invariant 2 (2026-12-18, #152)**: `AGENTS.md` is
  routing only (about 40 lines: where am I, where everything lives, where to
  go for task X). Content rules moved to their homes: workflow, TDD, PR,
  issue-state and quality-gate details to `docs/wiki/workflow.md`; stack,
  build/install and Android-free `core/` rules to `docs/wiki/architecture.md`;
  clean-code and formatting rules to `docs/CLEAN_CODE.md`; the ngrok
  no-start/no-move guardrail to `docs/wiki/tunnels.md`. No rule is lost; each
  has one home and AGENTS.md points to it.

- **Wiki log as shelf — ICM (2026-12-18, #153)**: `docs/wiki/log.md` is a
  catalog pointer; each merged PR adds its own entry file
  `docs/wiki/log/<date>-<pr>.md` with one line starting `- <date>`. The
  generated index (`docs/wiki/log/_index.md`) is rebuilt by
  `scripts/wiki_log_index.py` and is not committed, so parallel branches add
  entries without conflicting. The `wiki` CI job validates entries through
  that script (`--check`) alongside the link gate. Existing log entries were
  migrated verbatim into the shelf; pre-PR history keeps numeric order
  prefixes (`000-seed` …). The choice breaks the usual committed-index rule
  on purpose: it keeps the log merge-conflict-free (contract in
  `docs/wiki/log/CONTEXT.md`).

## Non-negotiables from the design

- Empty-registry honesty: route templates are suggestions, never seeded as
  real routes.
- herdr stays reachable through migration: directory proven on loopback/LAN
  with dummy registrations before the ngrok dev domain moves from Muse's
  machine to the phone.
- No endpoint or local candidate is ever revealed unauthenticated.
- Provider free terms respected: one tunnel per service, rotation for
  expiry/failover, no quota evasion.
- Registry and audit log exportable as JSON.
