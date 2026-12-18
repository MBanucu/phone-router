# Tunnels

- HTTP: Cloudflare Quick primary; Pinggy/localhost.run/Serveo/zrok failover.
- SSH: bore.pub primary; Pinggy TCP failover. Keys only, pinned host key.
- One tunnel per service; rotation for expiry/failover only; respect free
  provider terms, no quota evasion.
- Ngrok dev domain = stable name + control plane only, base URL is config
  so an own domain can replace it. Embedded ngrok termination is a spike
  (ngrok-java alpha); fallback: external ngrok agent in Termux forwarding
  to the directory port. Do not move the domain without Michael (Epic 7).
- Provider limits/interstitials were Dec 2026 research; re-check before
  building supervisors (Epic 3). SSE flushing through ngrok unverified.
