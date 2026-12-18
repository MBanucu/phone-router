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
- Not wired into endpoint publishing/events or resolution yet; those land with
  M4.1 tasks #76-#78 and #82. Decision 0072.
