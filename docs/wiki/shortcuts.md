# Local shortcuts

Ranked candidate list, client probes: loopback -> hotspot/LAN -> USB
tethering -> overlay -> ephemeral tunnel -> proxy fallback.
Authorized clients only; per-service shortcutMode auto/never/local-only.

- Example: laptop on phone hotspot resolves herdr and gets the phone's
  local hotspot IP instead of the public tunnel URL.
- Candidates published/withdrawn dynamically. Android randomizes the
  hotspot subnet — never hardcode 192.168.43.1.
- LAN forwarder binds hotspot/LAN address only; browsers stay on tunnel path.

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
- The source SPI itself has no Android/router wiring yet; endpoint publication
  lands with #77 below, while #76 interface logging, #78 agent candidates and
  #82 remain. Decision 0072.

## Endpoint publication (#77)
- `EndpointCandidatePublisher` takes `SqliteEndpointDao` plus `CandidatePublisher`:
  `sync(service, port, now)` refreshes all sources and writes the merged ranked
  local candidates into the current endpoint record; `withdraw(service, now)`
  withdraws all source offers and removes local candidates; `sweep(now)` removes
  expired candidates from every endpoint record. Non-local candidates already on
  the endpoint (`tunnel`, `proxy-fallback`) are kept.
- `SqliteEndpointDao.updateCandidates(service, generation, candidates)` updates
  only `candidates` under a service+generation fence and does not advance the
  generation, so an agent's lease heartbeat stays valid. It records a
  `candidates.changed` event in `event_log` only when the list changes and
  publishes it after commit through the shared `EventHub`; reconnect snapshots
  carry the current candidate list.
- Authorized `/_resolve` shows published local candidates; unauthorized callers
  still get only tunnel/proxy-fallback candidates. Decision 0074;
  `scripts/verify-candidates.sh` toggles a fake hotspot interface and shows
  resolve output plus `candidates.changed` events before and after.
