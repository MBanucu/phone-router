# Tunnels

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
