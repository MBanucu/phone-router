# Tunnels

## Provider plugin SPI (T3.1.0)
- `core.tunnel.TunnelProviderPlugin` is the one SPI every provider implements:
  `id` (concrete `TunnelProvider`, never `auto`), `capabilities`,
  `start(localPort) -> TunnelEndpoint {provider, address, expiresAt?}`,
  `health`, `stop`. Services select a provider by id through
  `TunnelProviderRegistry`; they never name a runner class.
- `TunnelCapabilities` describes transport protocols (http/tcp/udp), address
  shape (public-url or host-port), optional lifetime, expiry-known,
  interstitial, auth modes (none/ssh-key/account-token), runner requirement
  (embedded, binary name or ssh) and quota notes. `expiryKnown` needs a
  lifetime; protocols and auth modes must be non-empty.
- The registry rejects duplicate or `auto` ids, orders providers by id and
  renders a markdown capability table from the descriptors (`CapabilityTable`).
  Runners #60-#63 implement the SPI; decision 0060.

## Providers
- HTTP: Cloudflare Quick primary; Pinggy/localhost.run/Serveo/zrok failover.
- SSH: bore.pub DNS verified dead 2026-12-18 (REFUSED) — not usable;
  Pinggy TCP works (60-min expiry); Tailscale serve also works for
  phone sshd. Re-decide SSH data plane in Epic 3. Keys only, pinned host key.
- One tunnel per service; rotation for expiry/failover only; respect free
  provider terms, no quota evasion.
- Ngrok dev domain = stable name + control plane only, base URL is config
  so an own domain can replace it. Embedded ngrok termination is a spike
  (ngrok-java alpha); fallback: external ngrok agent in Termux forwarding
  to the directory port. Never move the domain or start ngrok without
  Michael's explicit go-ahead (Epic 7).
- Provider limits/interstitials were Dec 2026 research; re-check before
  building supervisors (Epic 3). SSE flushing through ngrok unverified.
