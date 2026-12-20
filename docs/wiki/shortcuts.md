# Local shortcuts

Ranked candidate list, client probes: loopback -> hotspot/LAN -> USB
tethering -> overlay -> ephemeral tunnel -> proxy fallback.
Authorized clients only; per-service shortcutMode auto/never/local-only.
Privacy (#85, decision 0083): `/_resolve`, redirects, events/SSE and webhook
payloads classify local/private hosts fail-closed (`AddressPrivacy`); anonymous
and other-gadget callers get public-only candidates/fallbacks and 404 for a
private endpoint, while the directory, owning gadget and valid browser session
keep the full local view. Candidates are filtered by both kind and address host
so a mislabeled private literal cannot leak; mDNS hostnames such as `.local`
are treated as local.

- Agent probing (#95, decision 0086): `phone-router-agent resolve <service>
  --probe` walks the directory-returned candidates in rank order sequentially
  and stops at the first reachable one (sequential best-first). Local kinds
  (`loopback`, `hotspot`, `lan`, `usb`, `overlay`) use TCP connect;
  `tunnel`/`proxy-fallback` use HTTP HEAD with no bearer token and no redirects
  (HTTP < 500 counts reachable, 5xx fails). Per-candidate timeout is 500 ms,
  overall deadline 2 s, expired candidates and unknown kinds fail closed
  without dialing, and only returned `candidates[]` are probed (never
  endpoint/fallback or local enumeration). Results print `chosen:` plus each
  attempted result (`ok`/`failed`/`cached-ok`/`cached-failed`) and detail;
  `--probe --json` adds `chosen`/`probes` to the lookup JSON; no reachable
  candidate exits 4. The prober's in-memory cache is keyed by
  service+candidate kind+address+generation, negative 30 s / positive 5 s
  capped by candidate expiry; a generation change invalidates immediately.
- SSH ProxyCommand (#97, decision 0090; #397, decision 0181):
  `phone-router-agent ssh-proxy <service>` resolves fresh per connection,
  keeps ranked direct TCP candidates (`loopback`, `hotspot`, `lan`, `usb`,
  `overlay`) plus a valid TCP endpoint lease, removes `tunnel`/
  `proxy-fallback` HTTP entries, probes each target with a TCP connect and
  optional bounded SSH-2.0 banner read, repeats failed probes up to three
  attempts in a 5 s budget, dials the chosen target and pipes stdin/stdout
  for SSH, failing closed with exit 4 when no TCP target is reachable. Host
  key pinning docs and example `ssh_config` files are in [ssh](ssh.md),
  [`config/ssh_config.example`](../../config/ssh_config.example) and
  [`config/ssh_config.ssh-dir.example`](../../config/ssh_config.ssh-dir.example).
- Example: laptop on phone hotspot resolves herdr and gets the phone's
  local hotspot IP instead of the public tunnel URL.
- Candidates published/withdrawn dynamically. Android randomizes the
  hotspot subnet — never hardcode 192.168.43.1.
- LAN forwarder binds hotspot/LAN address only; browsers stay on tunnel path.
- Directory served on hotspot/Wi-Fi/USB addresses only while the interface is
  up; no wildcard, cellular or public bind.

## Shortcut modes (#84)
- `ShortcutMode.allowsTunnel()` is true for `auto` and `never`;
  `allowsLocalExposure()` is true for `auto` and `local-only`. The mode is read
  from the route on every tick/request, so an admin update takes effect next
  tick.
- Matrix: `auto` allows tunnel plus local shortcuts; `local-only` denies/stops
  tunnels, hides public `endpoint`/`fallback` in `/_resolve` (unauthorized
  callers get 404) and filters non-local candidates while keeping local
  candidates, forwarding, mDNS and LAN exposure; `never` keeps the public
  tunnel but hides all local candidates (even from authorized callers), stops
  forwarding, suppresses mDNS and hides the route from the LAN directory.
  Redirects require `allowsTunnel()` (404 on `local-only`).
- Enforcement wiring: `TunnelSupervisor` checks the mode on start/restart/
  failover/rotation and `stopDisallowedTunnels()` runs from `RouterHandler.tick`
  and `CandidatePublicationLoop.tick`;
  `EndpointCandidatePublisher.withdrawLocalExposure` withdraws all source
  offers and stored local candidates for `never` before the 5 s sync throttle;
  `ShortcutForwardTargets`
  covers active loopback routes and running managed services; `LanShortcutModeGuard`
  wraps only the LAN directory handler to 404 `never` services and filter them
  from `GET /_admin/routes`. Decision 0084; `ShortcutModeTest` is the mode x
  surface matrix plus runtime flip tests.

## CandidateSource SPI (#195)
- `core.shortcut.CandidateSource` plugin SPI: `kind()` (`CandidateSourceKind`:
  `interface`, `agent`, `mdns`, `tailscale`, `usb`, `static`),
  `capabilities()` descriptor (`kinds`, `description`) and
  `collect(CandidateRequest {service, port}, now) -> List<SourceCandidate {kind,
  address, ttl}>`; empty list withdraws the source's offers.
- `CandidateSourceRegistry` resolves by kind (no duplicates), lists by wire
  value and renders `CandidateSourceCapabilityTable` markdown
  (`| Source | Kinds | Description |`).
- Built-in sources: `InterfaceCandidateSource` (hotspot/LAN interfaces),
  `UsbCandidateSource` (rndis/usb), `AgentCandidateSource`
  (register/withdraw local candidates per service), `StaticCandidateSource`
  (configured per-service entries), `MdnsCandidateSource` (injected hostnames)
  and `TailscaleCandidateSource` (injected addresses; `TailscaleCliAddresses`
  wraps `tailscale ip -4`). Interface providers are injectable fakes for JVM
  tests; production uses `NetworkAddresses.system()`.
- `CandidateMergeStrategy` drops expired entries, dedupes kind+address keeping
  the longest expiry and ranks loopback → hotspot → LAN → USB → overlay →
  tunnel → proxy fallback (then address/kind). `CandidatePublisher` stores
  offers per source/service with TTL (`refresh`/`refreshAll`/`publish`),
  supports `withdraw`/`withdrawAll` and returns merged ranked `candidates`.

## Agent-registered candidates (#78)
- `AgentCandidatePublisher` registers agent-supplied LAN/overlay candidates
  for an existing endpoint: it validates local kinds via `AgentCandidateSource`,
  publishes remaining-TTL offers through `CandidatePublisher` (`agent` source)
  and writes the merged ranked list to the endpoint record with
  `SqliteEndpointDao.updateCandidates` without advancing the generation.
  Other sources' candidates are preserved; re-registering replaces only the
  previous agent candidates; `withdraw` removes them. `GET /_resolve/<service>`
  returns them to authorized callers only. Decision 0074;
  `scripts/verify-agent-candidates.sh` drives a fake agent registration and
  checks resolve.
- Shortcut mode filtering applies to these candidates too (see Shortcut modes
  above, #84); decision 0108.

## LAN forwarder (T4.2.1, #80)
- `core.shortcut.LanForwarder` binds one TCP listener per (hotspot/Wi-Fi/USB
  address, service port) and relays bytes to the service's loopback upstream
  (`127.0.0.1`, `::1` or `localhost`) on the same port. Each tick reconciles
  listeners with the current interfaces and targets: new addresses/services
  bind, removed ones close, existing listeners stay.
- Bind addresses come from `InterfaceEnumerator` (cellular interfaces are
  skipped by kind) and `BindAddressPolicy` allows only private IP literals
  (10/8, 172.16/12, 192.168/16, 100.64/10, IPv6 ULA/site-local); wildcard,
  loopback, link-local, multicast, hostname and public addresses are refused.
  `LoopbackUpstream.parse` is the SSRF guard shared with
  `CandidatePublicationLoop`: routes with a non-loopback upstream never
  produce a forward target.
- Targets come from `ShortcutForwardTargets`: running managed services
  (`TunnelSupervisor.activeServices` → `127.0.0.1:localPort`) and active routes
  whose upstream is loopback and whose `shortcutMode` allows local exposure
  (`auto` and `local-only` forward; `never`/paused/draft and non-loopback routes
  do not). Route iteration keeps `local-only` forwarding without a tunnel
  endpoint.
- Bounded and fail-closed: a semaphore caps connections
  (`ForwarderConfig.maxConnections`, default 16), a fixed daemon worker pool
  has twice that many threads, idle sockets close after the idle timeout
  (default 60 s), bind failures log a warning and retry without wildcard
  fallback, and connection cap overflow closes the socket. `ForwarderLog`
  records started/stopped/refused/bind-failed transitions.
- Wiring: `RouterHandler.localForwarder(InterfaceEnumerator, ForwarderLog)`
  builds it from the shared DAOs and supervisor; `RouterService` ticks it on
  the existing 1 s rotation thread after candidate publication and closes it
  on shutdown. Decision 0110; `scripts/verify-lan-forwarder.sh` reaches a
  dummy loopback service through the hotspot address and shows the port
  closed after hotspot off.

## LAN directory (T4.2.2, #81)
- `core.shortcut.LanDirectoryServer` runs one `HttpServer` per up
  hotspot/Wi-Fi/USB private address on the directory port, reconciled on the
  same 1 s tick as the LAN forwarder: new addresses bind, disappeared ones
  close, existing ones stay. Addresses come from `InterfaceEnumerator` and
  `BindAddressPolicy`; wildcard, loopback, public, link-local, multicast,
  hostname and cellular addresses are refused and logged once per transition.
  Enumeration failure closes every LAN listener; bind failures log once,
  retry next tick and never fall back to a wildcard bind. `LanDirectoryConfig`
  validates port/handler/log; `close()` stops listeners and is idempotent.
  `HttpServer.close()` joins its accept thread (bounded 1 s) so the socket is
  released before the close returns.
- The base directory server stays on `127.0.0.1`; `ServerSettings.BindMode`
  `lan`/`hotspot` no longer map to `0.0.0.0` and report the loopback address
  for stored-preference compatibility. `RouterHandler.lanDirectory(...)`
  builds the server; `RouterService` creates the shared auth handler chain
  once, ticks the LAN directory after the forwarder and closes it on
  shutdown.
- `RouterHandler.lanDirectory` wraps the shared chain in
  `LanShortcutModeGuard`: routes with `shortcutMode=never` return 404 for
  `/_resolve/<service>` and `/<service>` on LAN and are omitted from
  `GET /_admin/routes`, while loopback management still lists every route.
  Auth is unchanged because every listener shares one handler chain
  (`TokenAuth` -> `LoginPage` -> `BrowserAuth` -> `RouterHandler`), session
  store and failed-auth throttle: unauthenticated callers get 404, admin
  bearer failures get 401 and throttle to 429, failed logins throttle to 429,
  valid logins still succeed. Plain HTTP on LAN is sniffable: session cookies
  always carry `Secure` (`HttpOnly; Secure; SameSite=Lax`) so browsers fail
  closed instead of resending a cookie over plain LAN HTTP; bearer tokens are
  unchanged and LAN is documented as trusted for public reads, HTTPS tunnel
  for authenticated/admin use. Decision 0081; `LanDirectoryServerTest`
  toggles a fake hotspot,
  `LanDirectoryWiringTest` drives the production factory and auth chain on
  the tick path, and `scripts/verify-lan-directory.sh` curls `/_health` via
  the hotspot IP, checks 401/404, public refusal and hotspot off/on.

## mDNS advertisement (T4.2.3, #82)
- `core.shortcut.ServiceAdvertisement` is the DNS-SD model for
  `_phone-router._tcp`: `directory(port)` advertises instance `phone-router`
  with TXT `role=directory`; `shortcut(service, port)` advertises instance
  `phone-router-<service>` with TXT `role=service` and `service=<service>`.
  Only these fixed attributes are constructible, so TXT records never include
  bearer tokens, private candidate addresses or loopback upstream details.
- `MdnsAdvertisementLoop` advertises the directory on the configured directory
  port plus `ShortcutForwardTargets` services (active loopback routes not
  `never` and running managed services) on their forwarded port, only while
  `InterfaceEnumerator` reports an up hotspot/Wi-Fi/USB interface with a
  private address accepted by `BindAddressPolicy`. Each tick reconciles
  targets, withdraws when the LAN/hotspot goes down or the loop closes, and
  unregisters/re-registers everything when the interface address signature
  changes.
- Async `AdvertisementRegistrar` results are fail-closed: a failure callback
  or thrown registration is not considered advertised and retries next tick; a
  late success after withdrawal is unregistered again; enumeration/target
  failures log and fail closed. `MdnsAdvertisementRegistrar` is the thin
  Android `NsdManager` adapter (`PROTOCOL_DNS_SD`, listener-only unregister,
  late-registration withdrawal). `RouterHandler.mdnsAdvertisements(...)` builds
  the loop from the shared interface enumerator/targets; `RouterService`
  creates it through `RouterService.createMdnsAdvertisements`, ticks it on the
  existing 1 s rotation thread after the LAN forwarder/directory, closes it on
  shutdown, and disables it if `NsdManager` is unavailable.
- Tests: `MdnsAdvertisementTest`, `MdnsAdvertisementLoopTest` and
  `MdnsAdvertisementWiringTest`; decision 0082. `scripts/verify-mdns.sh` toggles
  a fake hotspot and notes the laptop check `avahi-browse -rt _phone-router._tcp`
  (macOS: `dns-sd -B _phone-router._tcp`).

## Interface enumeration (T4.1.1, #76)
- `core.shortcut.InterfaceEnumerator` enumerates up interfaces via
  `java.net.NetworkInterface` and keeps hotspot (`ap*`, `ap_br_ap*`,
  `swlan*`, `softap*`), Wi-Fi (`wlan*`) and USB (`rndis*`, `usb*`), with
  non-loopback/non-link-local IPv4+IPv6 addresses (IPv4 first). Other
  interfaces (loopback, cellular, p2p) are skipped.
- `RouterService` logs one deterministic info line per service start:
  `local interfaces: hotspot ap0 [10.163.139.67, 2a02:...]; wifi wlan0
  [...]; usb rndis0 [...]`, or `local interfaces: none`; enumeration errors
  log a warning. #77 below publishes TTL candidates into endpoint records
  and emits withdrawal events. Decision 0075.

## Endpoint publication (#77)
- `EndpointCandidatePublisher` takes `SqliteEndpointDao` plus `CandidatePublisher`:
  `sync(service, port, now)` refreshes all sources and writes the merged ranked
  local candidates into the current endpoint record; `withdraw(service, now)`
  withdraws all source offers and removes this publisher's candidates;
  `sweep(now)` removes expired candidates from every endpoint record. Candidates
  from other sources (agent registrations, tunnel/proxy-fallback) are kept; this
  publisher only replaces the candidates it previously published.
- `SqliteEndpointDao.updateCandidates(service, generation, candidates)` updates
  only `candidates` under a service+generation fence and does not advance the
  generation, so an agent's lease heartbeat stays valid. The 2-argument overload
  (agent publication, #78) delegates to the same fenced path. It records a
  `candidates.changed` event in `event_log` only when the list changes and
  publishes it after commit through the shared `EventHub`; reconnect snapshots
  carry the current candidate list.
- Authorized `/_resolve` shows published local candidates; unauthorized callers
  still get only tunnel/proxy-fallback candidates. Decision 0078;
  `scripts/verify-candidates.sh` toggles a fake hotspot interface and shows
  resolve output plus `candidates.changed` events before and after.
- Production wiring: `ShortcutCandidateSources.system(InterfaceEnumerator)`
  registers `InterfaceCandidateSource` + `UsbCandidateSource` over the #76
  enumerator (`NetworkAddresses.from`); `RouterHandler.candidatePublication`
  builds `CandidatePublicationLoop`; `RouterService` ticks it in the existing
  1 s rotation thread. Every tick sweeps expired candidates; every 5 s
  (`DEFAULT_SYNC_INTERVAL_MILLIS`) it syncs running managed services plus
  registered endpoints with phone-local route upstreams (`localhost`,
  `127.x.x.x`, `::1` with an explicit port), skipping remote upstreams.
  `TunnelSupervisor` stop listeners call `EndpointCandidatePublisher.withdraw`
  when a service stops; `CandidatePublicationWiringTest` proves tick -> endpoint
  record -> resolve, throttling, sweep and stop withdrawal.
