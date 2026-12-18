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
- Phone-side candidate publishing into endpoint records/events and shortcut
  modes are still landing with M4.1 tasks #76-#77 and M4.3 #84. Decision 0072.

## Interface enumeration (T4.1.1, #76)
- `core.shortcut.InterfaceEnumerator` enumerates up interfaces via
  `java.net.NetworkInterface` and keeps hotspot (`ap*`, `ap_br_ap*`,
  `swlan*`, `softap*`), Wi-Fi (`wlan*`) and USB (`rndis*`, `usb*`), with
  non-loopback/non-link-local IPv4+IPv6 addresses (IPv4 first). Other
  interfaces (loopback, cellular, p2p) are skipped.
- `RouterService` logs one deterministic info line per service start:
  `local interfaces: hotspot ap0 [10.163.139.67, 2a02:...]; wifi wlan0
  [...]; usb rndis0 [...]`, or `local interfaces: none`; enumeration errors
  log a warning. Publishing candidates with TTL + withdraw events is #77.
  Decision 0075.
