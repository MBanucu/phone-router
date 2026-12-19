# Protocol (adopted defaults, see DECISIONS.md)

- Control plane: one long-lived WSS per gadget via ngrok (/_agent, /_events)
  plus lookup GETs. No polling.
- Agent flow: manifest declare -> admission -> lease -> register
  endpoint/candidates -> heartbeat/health. A register message
  `{type:"register", service, provider, endpoint, expiresAt, candidates[]}`
  from an admitted gadget flips the registry at the lease generation; a
  stale lease is rejected and resolve returns the new endpoint. Heartbeat
  `{type:"heartbeat", service, generation, health}` renews the lease window;
  an unrenewed lease is withdrawn at `leaseExpiresAt` and lookups return 404.
  A stale generation or late heartbeat cannot renew or revive a lease. On
  reconnect the agent sends `{type:"reconnect", ..., lease?}` with its
  existing lease: unchanged tunnels keep their generation (no mass rotation),
  only a changed tunnel advances that service, stale generations are
  rejected, and a phone that is behind (or missed the row) adopts the live
  agent's generation. The 1 s server tick sweeps overdue command deadlines
  and expired leases.
- Admission: manifest `{type:"manifest", service, tunnelOwner, prefer[],
  constraints, upstream}` -> lease `{leaseId, generation, rotateBy}` or
  refusal with a reason. `supervised`/`phone` (phone-managed) with a remote
  upstream is refused; `service` may use remote upstreams. Phone orders
  `rotate-now`, `teardown`, `revoke` as `{type:"command", commandId, command,
  service, deadline}`; the owner ACKs with `{type:"command.ack", commandId,
  service}`. A command that misses its deadline (or has no live agent socket)
  escalates by withdrawing the service endpoint. Supervised mode adds
  `command:"supervise"` with an ordered concrete `providers` list plus
  `deadline`: the phone sends its viable provider order from the service
  strategy, the owner executes the order (failing over along the list before
  the deadline) and ACKs, and an ignored order escalates at the deadline.
  The server issues `rotate-now`/`teardown`/`revoke` from handover, supervisor
  stop and gadget-revocation paths to connected agent owners with a 15 s ACK
  deadline; a failover handover for a `supervised` owner sends the
  `supervise` provider order from the admitted manifest strategy before
  falling back to `teardown`.
- Agent socket (T2.1.1): `WSS /_agent` (TLS at ngrok; plain `ws` on loopback)
  upgrades with the per-gadget bearer token, resolves the gadget from the
  token hash (missing bearer 401; unknown gadget closes 1008), registers the
  socket for phone commands, and dispatches text frames by `type`:
  `manifest` (admit, reply with the lease decision, remember the per-service
  admitted agent), `register` (admitted service, foreign-owner rejection,
  `EndpointRegistrar.flip`), `reconnect` (existing or nested `lease`,
  `ReconnectReconciler`), `heartbeat` (ownership check,
  `LeaseHeartbeat.renew`), and `command.ack` (gadget+deadline bound). Unknown
  or malformed message types get an `{"type":"error","code":"bad_request",
  "reason":...}` frame and close 1002; binary messages close 1003; ping/pong
  and close 1000 still work.
- Agent client (#89): the Go agent (`agent/client`) dials `<directoryUrl>/_agent`
  over `wss` (plain `ws` only for loopback/private/local hosts per config)
  with the per-gadget bearer token, sends one `manifest` per configured
  service (`tunnelOwner: supervised`, `prefer:[provider]`, HTTP services
  `constraints:{}` and `upstream: http://127.0.0.1:<localPort>`, TCP services
  `protocol:"tcp"` `constraints:{"protocol":"tcp"}` and
  `upstream: tcp://127.0.0.1:<localPort>`) and strictly parses the
  `admitted`/`lease` reply (`leaseId`, `generation`, `rotateBy`) or refusal
  reason. Error frames, malformed/non-text frames, refusals, close 1002/1003/
  1007/1008/1009/1010/4xxx and HTTP 4xx handshakes (except 408/429) are
  terminal fail-closed errors with no retry; transport drops reconnect with
  exponential backoff 1 s→30 s and jitter, answering server pings and sending
  periodic client pings. Context cancellation stops the client promptly.
  Tunnel spawn/registration (#90, decision 0087): after admission the agent
  spawns one provider tunnel per service (argv templates mirroring the Java
  runners, no shell interpolation), parses the endpoint with Java-equivalent
  rules, validates it with the server address rules, probes the local upstream
  (HTTP `<500` for default services, TCP connect for `protocol: tcp` Pinggy
  services, decision 0149)
  (HTTP status < 500, bounded retries) before sending the exact
  `{type:"register", service, provider, endpoint, expiresAt, candidates:[]}`
  frame (provider fixed lifetime or 24 h fallback). Tunnel deaths clear the
  endpoint and restart with 1 s→30 s exponential backoff+jitter; live endpoints
  are re-registered after control reconnect; shutdown, terminal failures and
  server `revoke`/`teardown` commands kill the process-group tree (revoke/
  teardown disable the service and send `command.ack`). Heartbeats, rotation
  and supervised orders (#91, decision 0115): every admitted service sends
  `{type:"heartbeat", service, generation, health}` every third of its lease
  window (window from `rotateBy-now` when plausible, else `Options.LeaseInterval`,
  else 15 min; past/far `rotateBy` falls back as clock skew), reporting
  `healthy` while an endpoint is registered and `unhealthy` otherwise. The
  Java server has no heartbeat ACK: heartbeat write/transport failure or a
  failed deadline rotation makes `Run` reconnect and re-register live tunnels
  without respawning them. `rotate-now` and the `rotateBy` deadline start a
  replacement tunnel (same configured provider), and `supervise` tries the
  framed provider order in sequence, skipping unsupported or failed providers
  before the command deadline; the first attempt that registers a new endpoint
  is promoted, then `command.ack` is sent for commands only, and the old
  process group is stopped. A failed command rotation keeps the old tunnel and
  sends no ACK; a failed deadline rotation reconnects. Rotations are serialized
  per service, use the client lifecycle context (replacement survives later
  reconnects), and do not hold locks across I/O.
  Phone-unreachable behavior (#92, decision 0116): after admission per-service
  deadlines are seeded from the last `rotateBy`/lease timing and run on the
  client lifecycle, not the WSS session. While the directory is down tunnels
  keep serving, the lease deadline still triggers make-before-break rotation
  offline, and endpoint updates/rotations are queued as the current endpoint
  without a registration error. On reconnect the agent re-declares manifests
  and registers only the current queued endpoint per service (never a stale
  retired one) without respawning live tunnels; reconnect/retry logs follow the
  capped 1 s→30 s backoff cadence. Online deadline-rotation failures still
  close the session and reconnect.
  Server network-change reconnect (#104, decision 0122): the phone's 1 s tick detects stable
  interface-set changes, re-probes/restarts unhealthy phone-managed tunnels, and closes live
  `/_agent` sockets through `AgentCommandChannel.disconnectAll()`; the Go agent then reconnects
  on its capped 1 s→30 s backoff+jitter path, re-admits manifests and re-registers current
  endpoints.
  Verified against the real Java fixture by `scripts/verify-agent-client.sh`
  (resolve returns the fake tunnel endpoint; shutdown kills the tunnel).
  Epic 7 loopback smoke `scripts/verify-smoke.sh` (decision 0123) combines the
  real Go agent, fake tunnel, Go subscriber daemon and loopback dummy HTTP
  service through register, resolve, redirect, forced handover generation
  flip, ACK and old-endpoint retirement without ngrok or public endpoints.
- Subscriber daemon cache (#96, decision 0088): `agent/subscriber` /
  `phone-router-agent daemon [--cache FILE]` connects to `/_events` with the
  per-gadget bearer token, sends `{"services":[...],"since":{...}}` from
  cached generations, and requires `subscribed` plus exactly one `snapshot`
  before events. Events are applied only generation-monotonically (`changed`
  strictly newer; `candidates.changed` same-or-newer; stale/duplicate
  ignored, no cache write, no ACK). The cache file is versioned JSON
  (`version`, `updatedAt`, `services` map with lookup fields only, never the
  token), written via 0600 temp file + fsync + rename + directory fsync
  before memory commit. An applied event with `handoverId` sends
  `{"type":"endpoint.ack","handoverId":...,"service":...,
  "activeSessionsOnOld":0}` only after that fsync. Reconnect snapshot
  reconcile applies higher/equal generations, ignores lower positive ones,
  drops `generation: 0` services, and settles retired fallbacks. While WSS
  is down the daemon polls `/_resolve/<service>` (pull fallback, no ACK) and
  keeps stale unexpired cache entries; cache reads report age/staleness
  warnings and refuse entries past `expiresAt`. Terminal server error,
  protocol/policy closes, 401/403/400 handshakes and cache failures stop
  fail-closed; transport failures reconnect with 1 s→30 s backoff+jitter.
- Directory-owned lease control (#331, decision 0157): manifest admission can
  arm a tunnel lease with optional strict `providers` (concrete unique ids),
  `templates` (`provider`, `protocol`, optional `lifetimeSeconds`, `argv`
  tokens with `{port}`/`{knownHosts}` placeholders) and
  `directoryRotation:true`; legacy admissions omit them. `LeaseController`
  records `started -> registered -> published -> probing -> active ->
  draining -> retired` per generation, rejects stale/cross-gadget/unarmed
  registrations before the registry flip, updates health on heartbeat, sends
  at most one `supervise` provider order per due lease when the agent socket
  is connected, retires draining generations on ACK, and retires fail-closed
  on overdue commands, expiry, gadget revocation, handover retirement and
  shutdown. The Go agent validates armed templates against its local
  allowlisted provider argv, renders only the validated port/known-hosts
  path, spawns/rotates with the armed provider order, and disables local
  deadline rotation when `directoryRotation` is set while still sending
  heartbeats; malformed arms are terminal protocol errors.
- Events (T2.2.1): `GET /_events` upgrades with the bearer token; the first
  text frame `{services:[...]}` is authorized per service (a gadget token
  may watch only services its current endpoint owns). Any unauthorized
  service refuses the whole subscription (`error`/`forbidden`, close 1008);
  allowed subscribe gets `{"type":"subscribed","services":[...]}`. The
  subscribe snapshot is one `{"type":"snapshot","services":[...]}`
  message sent right after the `subscribed` ack, before any pushed or
  replayed event: each subscribed service gets its current lookup fields
  (or `generation: 0` when it has no endpoint), internals stay hidden, and
  unsubscribed services are never included. The subscribe message may add
  `since:{service:generation}`; after the snapshot the server replays
  logged events (`endpoint.changed` on flip, stored in the `event_log`
  table in the flip transaction) for subscribed services with generation
  above the cursor, in `seq` order; no cursor entry means no replay, and
  events outside the subscription are never read. The log is bounded to
  the latest 1000 events / 24 h, and each prune records the highest pruned
  generation per service (`event_log_floor`); when a service's `since`
  cursor is below that floor, its snapshot entry carries `resync: true`
  and no replay events for it are sent, so the client takes the snapshot;
  cursors at or above the floor and other subscribed services replay
  normally. A committed flip also pushes its `endpoint.changed` event live
  to subscribers of that service with the same wire fields (including
  `seq`); each subscriber has a bounded queue and writer thread, a dead or
  slow subscriber is dropped or its overflow events dropped without blocking
  the others or the flip, and the live subscription is registered before
  replay then activated with replayed-seq dedupe so no flip falls between
  snapshot and subscribe and none is delivered twice. Then   endpoint.prepared/changed/retired,
  service.offline; generation fencing, per-service ACL. Shortcut candidate
  changes publish `candidates.changed` for the same generation with the
  endpoint's `candidates[]` (logged and pushed live; reconnect snapshots carry
  the current candidates). Push + snapshot;
  pull-only/webhook allowed per service. Read-only SSE variant: `POST
  /_events/ticket` (bearer token) issues a 60 s single-use ticket, and
  `GET /_events/sse?ticket=...&service=...&since=...` streams the snapshot,
  replay and live events as `id`/`event`/`data` frames behind the same
  per-service ACL; it registers its deferred hub subscription before replay,
  activates after writing snapshot/replay with replayed-`seq` dedupe, and
  revocation closes its socket/wakes keep-alive. Webhook delivery
  (`push-webhook`) POSTs the event JSON to the receiver with
  `X-Phone-Router-Timestamp` (epoch seconds) and
  `X-Phone-Router-Signature: sha256=<hex HMAC-SHA256 over
  '<timestamp>.<body>'>`; a 2xx response is accepted, the poster connects to
  the guard-resolved pinned address with Host/SNI verification and reads only
  the status (no redirects). Targets must be http(s) and resolve only to
  public addresses (loopback, private, link-local, CGNAT,
  documentation/reserved/benchmarking, unique-local, multicast,
  NAT64/discard/6to4/Teredo and mapped/compatible/translated addresses are
  refused); the guard resolves once per delivery and retries reuse the pinned
  target. Transient failures (429, 5xx, network errors) retry up to 4 total
  attempts with exponential backoff 1 s, 2 s, 4 s capped at 30 s; other
  statuses stop at once. `WebhookNotifier` subscribes to the committed
  event publisher alongside `EventHub` for flips and handover retirements and
  delivers on a bounded daemon worker pool (4 workers, 64 queued tasks, drop
  on overflow) so slow receivers cannot block flips/handovers;
  per-service targets are held in memory via `WebhookSubscription`.
- Event transports (SPI #196, decision 0114): `core.events.EventTransport`
  is the delivery SPI (`kind`, `capabilities {push, deliveryReceipts,
  ackCapable, description}`, `rejection(EventTransportRequest)`). The
  registry rejects duplicate transports, lists them by wire value and renders
  a markdown capability table; `BuiltInEventTransports.registry()` wraps the
  four existing transports with unchanged behavior: WSS (`/_events` push plus
  `endpoint.ack` receipts, the only `ackCapable` transport), SSE (ticketed
  read-only stream), webhook (signed public-only POSTs with 2xx receipts but
  not in the required ACK set) and pull (`/_resolve` + replay cursor).
  `EventTransportStrategy` defaults to the fallback chain `wss -> sse ->
  webhook -> pull`; the selector skips unavailable, unregistered or rejecting
  transports and fails closed on plugin exceptions. Subscriptions may configure
  the chain optionally (`SubscribeMessage.transports` on `/_events` or
  `transports=a,b` on `/_events/sse`), restricted to the transport the
  connection serves (a chain excluding it fails closed: WSS `bad_request` close
  1002, SSE 400). `RouterHandler` wires the registry into both event endpoints
  and exposes `eventTransports()`; `RouterService` constructs the built-in
  registry in production. ACL, privacy filtering, bounded queues, replay and
  snapshot behavior are unchanged.
- Handover: dual-serve; acquire replacement at max(T-5 min, 85% of T),
  health-check through the new tunnel (HTTP probe, status < 500, retries) before
  flip, notify, retire old after required ACKs or at ~T-1 min. Required set = connected ACK-capable
  subscribers snapshotted at start; offline and pull-only/browser
  subscribers never block, and mid-handover joiners get the new snapshot
  without joining the required set. ACKs report applied +
  `activeSessionsOnOld`; the pure `core.handover` state machine moves
  `AWAITING_ACKS` -> `DRAINING` -> `RETIRED` at `min(last ACK + drain
  grace, ackDeadline)`, and retirement lists missing ACKers. Per-service
  `handoverMode`: `ack-barrier` waits for required ACKs; `overlap-timer`
  dual-serves and retires at `ackDeadline` regardless of ACKs (ACKs still
  recorded); `immediate` retires at start. Leak/revoke skips the barrier
  in every mode. Wiring: a handover flips the registry to the replacement
  with the old endpoint as `fallback` and pushes `endpoint.changed` with
  `handoverId`, `reason`, `ackRequired` and `ackDeadline`; subscribers
  ACK on their `/_events` socket with `{type:"endpoint.ack", handoverId,
  service, activeSessionsOnOld}`; retirement clears the fallback and
  pushes `endpoint.retired` for the old generation with `missingSubscribers`
  when any.
- Ownership: exactly one owner per service and generation; generation is
  the fencing token; stale registrations and cross-gadget flips/adopts are
  rejected (`OwnershipConflictException`), except explicit administrative
  restore/import; lease expiry withdraws the endpoint at read time (404) and
  on the 1 s service tick. Tunnel owner per service: supervised (default) /
  service / phone. Endpoint/fallback/candidate addresses must be
  `http(s)://host[:port]` or `host:port` TCP with no whitespace/control/CR/LF.
- Virtual registrar (#328, decision 0153): optional publisher local DNS
  intercepts only the configured registrar hostname (`A 127.0.0.1`, `AAAA`
  NODATA, unrelated `REFUSED`, malformed `FORMERR`). Local HTTP
  `POST /api/register` `{name, origin}`, `POST /api/renew` `{name}` and
  `POST /api/delete` `{name}` require `Host` equal to the registrar hostname
  and `Authorization: Bearer <registrar key>` (throttled after repeated
  failures; valid key still succeeds), strict 4 KiB JSON, a single exact
  `application/json` media type with optional `charset=utf-8`, hostname names
  and loopback `host:port` origins. The HTTP contract is
  [registrar-api.openapi.json](../registrar-api.openapi.json) / guide
  [registrar-api.md](../registrar-api.md), enforced against the live server
  by the Go schema contract test (decision 0155). The agent translates these
  into gadget-bearer
  `POST /_publish` directory declarations `{action, name, origin?, generation,
  ttlSeconds?}`; the directory records `name -> origin` with owner gadget,
  generation fencing, expiry (one-year lease default, renewed by renew) and no
  endpoint lease. Directory responses are strict; stale/foreign declarations
  return 409, unknown/expired 404, malformed/identity failures fail closed.
- Auth: per-gadget tokens (hashed at rest) + directory login + service's
  own auth. Directory `TokenAuth` guards `/_admin`; `/_agent` and `/_events`
  enforce per-gadget bearer tokens themselves (`/_agent` closes 1008 for an
  unknown gadget, `/_events` refuses unauthorized services 1008 with 401
  before upgrade when no bearer is present). `/_resolve` is reachable without
  directory auth: unauthenticated callers and other-gadget tokens get local
  candidates, private fallbacks and private endpoint addresses filtered (a
  private endpoint returns 404 fail-closed), while the directory bearer, the
  gadget that owns the endpoint or a valid browser session gets the full view
  (#85, decision 0083). The directory token is provisioned on first start (32
  bytes SecureRandom; only its SHA-256 hash is stored and the plaintext
  surfaces once in the in-app token management UI, never in logs; the UI can
  rotate it to reveal a fresh token, decision 0095). Unauthenticated callers
  learn nothing, including existence, except public routes. Browser redirects
  need a session cookie issued by `GET /_login` (token form; 12 h in-memory
  session); protected and unknown paths return the same 404. The session
  cookie is `HttpOnly; Secure; SameSite=Lax`; because LAN plain HTTP is
  sniffable, a browser will not keep that `Secure` cookie over plain LAN HTTP
  (fail closed), while bearer tokens are unchanged and the local network is
  trusted for public reads only, with the HTTPS tunnel for authenticated/admin
  access (#81, decision 0081). Revoking a gadget
  clears its token hash, withdraws its endpoints in one transaction and
  closes its live event SSE/WebSocket sockets; both the admin endpoint (`POST
  /_admin/gadgets/<name>/revoke`) and the app UI go through the shared
  `GadgetTokens` service, and creating gadget tokens from the UI shows the
  plaintext once for clipboard copy while storing only its hash (#101,
  decision 0095).
- Auth provider SPI (#198, decision 0091): `core.auth.AuthProvider` exposes
  `kind()` (`basic`, `bearer`, `directory-login`, `mtls`, `tailscale-identity`),
  `capabilities {available, interactive, description}`, `authenticate(AuthRequest
  {surface, request})` returning `AuthIdentity {provider, subject}` or empty, and
  `rejection`; unavailable providers always reject. `AuthProviderRegistry` lists
  all built-ins by wire value and renders a capability table;
  `BuiltInAuthProviders.registry(directoryTokens, gadgets, sessions)` wraps
  existing bearer checks (directory verifier on admin, gadget lookup on
  agent/events, gadget-then-directory on resolve) and session-cookie directory
  login as available built-ins, while mTLS, Tailscale identity headers and basic
  auth are capability-declared unavailable stubs whose `authenticate` stays empty
  and `rejection` returns `unavailable` regardless of spoofed headers.
  `AuthSelectionConfig` maps surfaces `admin`, `directory`, `agent`, `events`,
  `resolve` to ordered `AuthStrategy` chains (defaults: admin/agent/events
  `bearer`, directory `directory-login`, resolve `bearer -> directory-login`),
  JSON `{"admin":["bearer"],...}`, missing surfaces fail fast.
  `AuthProviderSelector` walks the chain, skips unavailable/unregistered/throwing
  providers, falls back in order and fails closed when none authenticates.
  `RouterService`/`RouterHandler` wire the shared registry/config through
  `TokenAuth` (admin), `BrowserAuth` (directory), `TokenEndpointAuthorizer`
  (resolve) and as a viability gate for `/_agent` and `/_events*`; throttling
  (global+identity 429), opaque 401/404 privacy behavior and per-gadget ACLs are
  unchanged.
- HTTP boundaries (#220): requests have a 5 s per-read socket timeout and an
  absolute 5 s read deadline (slowloris), 16 active connections per client
  identity (plus the global 64-worker cap), and the parser rejects
  `Transfer-Encoding` and duplicate `Content-Length` (any case), validates
  header names/values and normalizes names to lowercase. JSON nesting is
  capped at 64. WebSocket upgrades preserve buffered bytes coalesced with the
  request and enforce a 30 s idle timeout with a server ping before closing
  1001.
- Rate limit: directory/redirect requests use a per-client-identity token
  bucket (first `X-Forwarded-For` address behind the loopback proxy, else the
  socket peer; 429 + Retry-After on empty bucket); /_health and /_admin are
  exempt. Failed auth attempts on /_admin bearer checks and POST /_login are
  throttled by `FailedAuthThrottle` with global plus per-identity buckets; a
  valid token/login still succeeds while failure buckets are exhausted. The
  loopback listener and LAN directory listeners share this handler chain,
  session store and throttle, so auth rules are identical on every address
  (#81).
- Resolution: browsers get `GET /<service>` → 302 with `Location` set to the
  current tunnel endpoint only for an existing active `redirect` route whose
  `publicPath` matches `/<service>` (and shortcut mode is not `local-only`);
  deep paths map (`/site/docs` → `<endpoint>/docs`), query string kept,
  `redirect` audited, unknown/paused/unrouted/expired service 404. Programs
  get JSON from `GET /_resolve/<service>` (endpoint minus internals).
  Unauthorized callers and other gadgets never see local candidates
  (loopback/LAN/hotspot/USB/overlay) or private/local candidate, fallback or
  endpoint addresses, only public tunnel/proxy-fallback paths; a private
  endpoint returns 404 fail-closed. Directory, owning-gadget and valid-session
  callers keep the full view. Browser redirects to a private endpoint likewise
  return 404 unless authorized. Expired candidates are omitted and
  unknown/expired services return 404. Response headers reject CR/LF to prevent
  response splitting.
  Unauthorized callers never see local candidates (loopback/LAN/hotspot/USB/
  overlay), only tunnel/proxy-fallback candidates; `shortcutMode=never` hides
  local candidates from authorized callers too, while `local-only` omits the
  public `endpoint`/`fallback` fields, filters non-local candidates and returns
  404 to unauthorized callers (decision 0084); expired candidates are omitted
  and unknown/expired services return 404. Response headers reject
  CR/LF to prevent response splitting.
  During overlap the lookup returns `{primary, fallback, retireAfter}`: the
  higher endpoint generation is primary, the older one is fallback, and
  `retireAfter` is the older endpoint's expiry in epoch ms.
  The Go agent's `resolve <service> [--json] [--probe]` client sends its
  config/env bearer token to `GET /_resolve/<service>` with a 5 s timeout and
  no redirects, preserves returned candidate rank order and maps 404 to exit
  3, 401/403 to exit 5 and network/timeout/unexpected status to exit 4.
  Without `--probe` it prints endpoint/generation/expiry countdown plus
  candidates or validated JSON. With `--probe` it probes returned candidates
  best-first (local kinds TCP connect, tunnel/proxy-fallback HTTP HEAD without
  the bearer and without redirects, 500 ms per candidate / 2 s overall), never
  probes endpoint/fallback or unlisted hosts, prints `chosen:` plus rank-order
  probe outcomes (`--probe --json` adds `chosen`/`probes`), keeps a short
  in-memory cache keyed by service+candidate+generation (30 s negative, 5 s
  positive, generation change invalidates), and exits 4 when none is
  reachable (decision 0086).
- Resolver local DNS (#329, decision 0152): `phone-router-agent resolver`
  serves loopback UDP DNS for `<service>.<suffix>` using the configured
  `resolver` block (`listen`, `suffix`, `upstream`, `answer` default
  `127.0.0.1`). A/AAAA answers use the configured answer IP with TTL bounded
  by lookup expiry and 30 s; other names forward to upstream UDP. Lookups
  come from `GET /_resolve/<directory-name>` using the full directory name
  (decision 0162, #341) with the agent bearer and are cached by
  generation/expiry (30 s refresh, concurrent lookup coalescing, unexpired
  stale fallback only for directory unreachable, 404 removes, auth/malformed
  fail closed); malformed packets get FORMERR/drop, invalid/nonexistent names
  NXDOMAIN, non-IN REFUSED, unsupported opcodes NOTIMP. Wire parsing,
  response/error encoding, upstream structure validation and TCP framing are
  shared with the registrar in `agent/dnswire` (decision 0154, #335). See
  [resolver](resolver.md).
- On-demand endpoint lease (#332, decision 0156): `GET /_resolve/<name>` with
  no unexpired stored endpoint checks the unexpired `published_names` row and,
  when shortcut mode allows tunnels, asks the owning publisher gadget over
  its live `/_agent` socket via strict exact-field wire messages:
  `{"type":"lease.request","requestId","service","deadline"}` ->
  `{"type":"lease.response","requestId","service","provider","endpoint",
  "generation","expiresAt"}` or `{"type":"lease.error","requestId","service",
  "code","reason"}`. `OnDemandLeaseBroker` (`AgentService.leases()`, wired in
  `RouterHandler`/`ResolutionRoutes`/`AgentEndpoint`) matches
  requestId+gadget+service+deadline, ignores foreign/mismatched/late replies,
  fails pending requests on socket close/replacement, bounds resolution at 3 s
  and does no I/O under its monitor. The directory validates the lease,
  applies local-address privacy via a synthetic endpoint view (owning
  gadget/directory token gets full view), audits `resolve`, returns the
  standard lookup JSON (`issuedAt = now`, `health: healthy`, empty candidates)
  and never stores/flips endpoints; unknown, expired, refused, offline,
  malformed or timed-out requests return 404 fail-closed. The Go agent's
  optional service `"onDemand": true` still manifests/admits but skips eager
  tunnel spawn and `register`; it handles `lease.request` per service
  serialized with the rotation lock, reuses a current unexpired endpoint or
  starts its supervisor bounded by request deadline/rotation timeout, and
  replies with provider/endpoint/admission generation/endpoint expiry;
  unconfigured service is `not_found`, disabled/unadmitted/past deadline/
  tunnel failure/timeout is `unavailable` with fixed reasons, failures retire
  the attempt and kill its process tree, and no token is logged or sent.
  Malformed/unknown lease frames close the agent socket 1002. Legacy stored
  endpoints and non-`onDemand` agent lifecycle are unchanged. The message
  contract is frozen in
  [on-demand-lease-protocol.schema.json](../on-demand-lease-protocol.schema.json)
  with guide [on-demand-lease-protocol.md](../on-demand-lease-protocol.md)
  (decision 0160, #337); Go `TestLeaseProtocolSchemaContractMatchesProduction`
  and Java `OnDemandLeaseProtocolSchemaTest` check the documented examples and
  bounds against production codecs.
