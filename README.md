# phone-router

A routing-directory server running as an Android app on Michael's phone.

The phone has no public IP. A stable ngrok dev domain reaches it, but the free
ngrok quota (1 GB + 20,000 HTTP requests/month) is far too small to proxy
service traffic. So the phone app is a **DNS-style directory**, not a proxy:

- **Control plane (through ngrok, kilobytes):** service registry, auth,
  "where is service X right now?" lookups, redirects, agent registration,
  endpoint-change events.
- **Data plane (bypassing ngrok):** each gadget spawns its own ephemeral
  tunnel next to its service (Cloudflare Quick, bore.pub, Pinggy, …) and
  registers the current endpoint with the phone. Clients resolve the stable
  name via the phone, then connect directly: client → ephemeral tunnel →
  gadget.

Gadgets that register and provide services: apps on the phone, Termux on the
phone, the NixOS laptop, and Muse's machine. Services: herdr (via ttyd or
native), SSH, HTTP APIs, websites, raw TCP.

Design source: the "Phone Server Architecture" space (Muse), 2026-12-17.
The space's 10 decision-log entries were all still open when implementation
started; this repo adopts the space's **recommended defaults** (see
[docs/DECISIONS.md](docs/DECISIONS.md)) until Michael decides otherwise.

- [docs/BRIEF.md](docs/BRIEF.md) — implementation brief (architecture,
  protocols, rules, acceptance criteria)
- [docs/DECISIONS.md](docs/DECISIONS.md) — adopted defaults + open questions
- [docs/NIX_FLAKE.md](docs/NIX_FLAKE.md) — flake outputs and NixOS resolver
  agent usage
- GitHub issues — epic → milestone → task split (old list archived in
  [docs/_archive/](docs/_archive/))

Status: implementation starting 2026-12-18, driven by freebuff on the phone,
reviewed by Muse.
