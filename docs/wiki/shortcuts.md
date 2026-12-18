# Local shortcuts

Ranked candidate list, client probes: loopback -> hotspot/LAN -> USB
tethering -> overlay -> ephemeral tunnel -> proxy fallback.
Authorized clients only; per-service shortcutMode auto/never/local-only.

- Example: laptop on phone hotspot resolves herdr and gets the phone's
  local hotspot IP instead of the public tunnel URL.
- Candidates published/withdrawn dynamically. Android randomizes the
  hotspot subnet — never hardcode 192.168.43.1.
- LAN forwarder binds hotspot/LAN address only; browsers stay on tunnel path.
