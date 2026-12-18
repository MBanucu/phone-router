---
title: Epic 7 loopback smoke verifier (#107)
description: "A deterministic end-to-end smoke script runs the Java directory fixture, Go agent with fake tunnel, Go subscriber daemon and loopback dummy HTTP service through register, resolve, redirect, forced rotation, ACK and old-endpoint retirement; wired in the CI verify job without ngrok or public endpoints."
status: accepted
date: 2026-12-18
tags: [epic-7, smoke, fixture, loopback, ci, agent, subscriber, handover]
type: decision
---

# Epic 7 loopback smoke verifier (#107)

`scripts/verify-smoke.sh` is the Epic 7 step 1 end-to-end smoke gate. It compiles the
Android-free `core/`, `SqliteCliDatabase` and the fixture
`test/dev/mbanucu/phonerouter/core/SmokeVerify.java`, builds `phone-router-agent`, starts a
loopback `python3 -m http.server` dummy service serving `smoke-dummy-ok`, and launches the Java
fixture with real `RouterHandler` wiring, a seeded gadget token and an active redirect route
`/dummy`. A fake `cloudflared` on `PATH` prints `https://smoke-tunnel.trycloudflare.com` so the Go
agent's real tunnel supervisor and registration path run without network access.

`scripts/verify-smoke.py` drives the stages fail-closed with explicit `PASS stage=...` lines and a
single `FAIL verify-smoke: <stage>: <reason>` line plus non-zero exit:

1. **register** starts the Go agent, waits for `/_resolve/dummy` generation 1 to return the fake
   tunnel endpoint, verifies the agent logged registration and the fake tunnel process tree is
   alive.
2. **redirect** requests `/dummy/hello?x=1` with the gadget bearer and requires a 302 to
   `https://smoke-tunnel.trycloudflare.com/hello?x=1`.
3. **subscriber** stops the agent (leaving the directory endpoint in place for the handover),
   starts `phone-router-agent daemon`, waits for its atomic cache to record generation 1 and for
   the directory fixture to report the connected event subscriber.
4. **rotate** posts to the fixture-only loopback `/_verify/rotate` route, which calls the
   production `HandoverCoordinator.start` to replace the endpoint with the loopback dummy URL and
   advance the generation to 2; this avoids the connected agent's `rotate-now` command racing the
   deterministic ACK barrier.
5. **ack** waits for the subscriber daemon's `endpoint.ack` output for the handover id after its
   cache fsync.
6. **retire** requires the fixture's retirement record to have old generation 1, new generation 2,
   zero missing subscribers and at least one acknowledgement, with the registry fallback cleared
   and the cache fallback removed.
7. **resolve-after / redirect-after** assert generation 2 resolves to the loopback dummy URL and
   follow the post-rotation redirect to the dummy service body `smoke-dummy-ok`.

The Java fixture seeds only the redirect route and gadget; the initial endpoint is created by the
real Go agent registration. Its `SerializedSqlDatabase` wrapper keeps the sqlite3 CLI fixture safe
under concurrent HTTP/WebSocket threads, and its `/_verify/state` read endpoint is loopback-only
diagnostic state used by the driver. No ngrok process, public tunnel,
domain move or live service is touched. `scripts/ci_wiring_check.py` classifies `SmokeVerify` and
the CI `verify` job runs `scripts/verify-smoke.sh` with the other deterministic verifiers.

Alternatives: relying only on separate handover/agent-client fixtures (rejected: never exercises
the full register-to-retire loop with the real Go binaries and dummy service together); mocking
the Go agent or subscriber with Python sockets (rejected: would skip tunnel spawn, subscriber
cache fsync/ACK and CLI output); using the agent's `rotate-now` path for the ACK barrier (rejected:
agent re-registration does not emit handover ACKs/retirement, and it races the fixture trigger);
running against ngrok/cloudflared on the network (rejected for this step: non-deterministic and
violates Michael's no-live-tunnel guardrail for step 1). Failure demonstration: breaking the
redirect route to `DIRECTORY` makes the script exit non-zero at
`FAIL verify-smoke: redirect: ...`.
