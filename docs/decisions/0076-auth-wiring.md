---
title: Directory token provisioning, scoped endpoint auth and failed-auth throttling (#216)
description: "Provision the directory token hash on first start, keep directory TokenAuth on /_admin only, enforce per-gadget agent auth with 1008 close and gadget-bound deadline-checked ACKs, and throttle failed auth with global plus per-identity buckets."
status: accepted
date: 2026-12-18
tags: [auth, security, agent, events, rate-limit]
type: decision
---

# Directory token provisioning, scoped endpoint auth and failed-auth throttling (#216)

`DirectoryTokenProvisioner` provisions the directory bearer token on first start when the
`settings` preference `auth_token_hash` is missing or blank. It uses `GadgetToken.generate()` (32
random bytes from `SecureRandom`, URL-safe base64), stores only the SHA-256 hash through a
`TokenHashStore` port, and returns the plaintext once. `RouterService` adapts SharedPreferences to
the port, commits the hash before the server starts, and logs the plaintext once at that moment;
later starts find the hash and neither reissue nor log the token.

`TokenAuth` now protects only `/_admin` with the directory token. `/_agent` enforces the
per-gadget bearer token in `AgentEndpoint` (missing bearer gets 401 before upgrade; a bearer that
does not resolve to a gadget row upgrades and immediately closes 1008). `/_events` enforces the
same per-gadget token through the service ACL and rejects a missing bearer with 401 before
upgrade. `/_resolve` follows the wiki protocol: it is not directory-TokenAuth gated, unauthenticated
callers get 404/endpoint JSON with local candidates filtered, and a directory or per-gadget bearer
token authorizes the full lookup (the `RouterService` resolution verifier accepts either).

`AgentEndpoint` registers only resolved gadgets, and `AgentCommandChannel` binds each pending
command to its target gadget and its deadline. An ACK clears a pending command only when the
sending socket's gadget and the service match and the ACK arrives before the deadline; ACKs from
other gadgets or at/after the deadline are ignored, leaving the command to escalate when the
caller sweeps `escalateOverdue`.

Failed authentication (admin bearer failures and failed `POST /_login` token submissions) is
throttled by `FailedAuthThrottle` with both a global bucket and a per-client-identity bucket.
Successful authentication does not consume either bucket and is never blocked by exhausted failure
buckets, so legitimate admin requests and agent reconnects keep working during guessing. The
client identity is `ClientIdentity.of(request)`: the first `X-Forwarded-For` address when the socket
peer is loopback (ngrok's local forwarder), otherwise the socket remote address; non-loopback peers
cannot spoof the forwarded header. Exceeded failures return 429 with `Retry-After`.

Alternatives: keeping directory TokenAuth on `/_agent`/`/_events` (rejected: directory and
per-gadget tokens share the Authorization header and cannot both be required); requiring directory
auth on `/_resolve` (rejected: contradicts the wiki contract that unauthenticated callers get
filtered tunnel/proxy candidates while unknown services still 404); keying failed-auth buckets only
by socket remote address (rejected: behind ngrok every client is 127.0.0.1, so one bucket becomes
global; a single global bucket also lets one source exhaust capacity for others); throttling before
verification (rejected: valid tokens/reconnects would fail while an attacker is throttled).
