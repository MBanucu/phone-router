---
title: "On-demand endpoint lease request from publisher (#332)"
description: "The directory resolves a published name without storing an endpoint lease by asking the owning publisher agent over its live /_agent control socket; the publisher lazily spins up or reuses its tunnel and returns the lease URL, and the directory relays the answer fail-closed without persistence."
status: accepted
date: 2026-12-19
tags: [agent, go, lease, on-demand, directory, publish, epic-10]
type: decision
---

# On-demand endpoint lease request from publisher (#332)

History: recorded as decision `0156` after rebasing onto main, where
[#335](https://github.com/MBanucu/phone-router/pull/345) added decision `0154`
for the shared DNS wire codec and
[#346](https://github.com/MBanucu/phone-router/pull/346) added decision `0155`
for the registrar API schema.

## Decision

- Directory resolution of a **published name** is on-demand. `ResolutionRoutes`
  still prefers an existing unexpired stored `Endpoint` row (legacy routes and
  services are unchanged). When no unexpired endpoint exists, it looks up the
  unexpired `PublishedName` by the requested service/name and asks the
  `OnDemandLeaseSource` for the owning gadget's lease. `RouterHandler` wires
  the shared `SqlitePublishedNameDao` and `AgentService.leases()`
  (`OnDemandLeaseBroker`) into `ResolutionRoutes`; the publisher is the gadget
  recorded on the declaration, reached over its outbound `/_agent` socket.
- The directory relays the returned lease as the existing `/_resolve/<service>`
  JSON (`service`, `provider`, `endpoint`, `generation`, `issuedAt = now`,
  `expiresAt`, `health: healthy`, `candidates: []`) after validating the
  published name's expiry, a shortcut mode that allows tunnels
  (`local-only` is 404 before any request), the lease's matching service and
  future expiry, and the same local-address privacy gate as stored endpoints
  (the owning gadget/directory token gets the full view; other callers cannot
  see a private address). Resolving records `resolve` audit at the lease
  generation. It never flips, writes, or updates the `endpoints` table and
  never caches the lease; every later resolve asks the publisher again.
- Fail closed on every failure path: unknown/expired published name, offline
  or unauthorized publisher socket, missing response, `lease.error`, malformed
  frame, mismatched request/service/gadget, timeout (3 s constant in
  `ResolutionRoutes`), expired or invalid lease, or `local-only` rejection all
  return 404 without storing state or leaking tokens/reasons.
- Wire protocol on the gadget's authenticated `/_agent` socket (strict JSON
  with exact field sets):
  - directory → agent
    `{"type":"lease.request","requestId":...,"service":<hostname>,"deadline":<epoch ms>}`
  - agent → directory success
    `{"type":"lease.response","requestId":...,"service":...,"provider":<concrete>,"endpoint":<validated address>,"generation":>=1,"expiresAt":>0}`
  - agent → directory failure
    `{"type":"lease.error","requestId":...,"service":...,"code":...,"reason":...}`
    with bounded printable text. Unknown/malformed lease frames are protocol
    errors that close the agent socket 1002, matching existing `/_agent`
    handling.
- `OnDemandLeaseBroker` owns pending directory requests keyed by request id.
  It validates gadget, service, deadline and connection lifetime on delivery,
  ignores foreign/mismatched/late responses, fails every pending request when
  its sender socket closes or is replaced, and bounds waits. No socket I/O or
  waiting happens while holding the broker monitor, so a slow sink or peer
  cannot block other gadgets or names. `AgentEndpoint` registers both the
  command sink and the lease sink on one live socket and closes both in
  `finally`; `AgentService` constructs the broker with the shared clock.
- Publisher agent (Go): optional per-service config `"onDemand": true`
  (`config.Service.OnDemand`, rendered by `--print-config` with token
  redaction as before). The agent still sends the manifest and receives the
  admission lease, but `activate` skips starting/registering that service's
  tunnel. `agent/client` handles `lease.request` frames in a bounded goroutine
  on the connection context:
  - validates configured/admitted/not-disabled service and request deadline;
  - serializes per service with the existing rotation lock, reuses a current
    unexpired endpoint, or starts/reuses the service supervisor and waits for
    an endpoint bounded by the request deadline and rotation timeout;
  - replies with the tunnel's provider, endpoint, admission lease generation
    and endpoint expiry (`expiresAt`); unknown service returns
    `code:"not_found"`, disabled/unadmitted/deadline/tunnel failure/timeout
    returns `code:"unavailable"` with a fixed reason (never a token);
  - on-demand endpoints are not sent as `register` frames, so the directory
    stores no endpoint lease; failures/timeouts retire the attempt fail
    closed and stop its process tree. Non-on-demand services still reuse a
    currently running endpoint for a request but never change their legacy
    eager lifecycle; a request without a running endpoint returns `unavailable`.
- `OnDemandLeaseRequest`/`OnDemandLeaseResponse`/`OnDemandLeaseError` Java
  records share fail-closed wire validation (`JsonObject.requireExactFields`,
  hostname service, printable request id/text, concrete provider, address,
  positive generation/expiry).

## Scope boundary

This implements the resolve side of use case 2 steps 2.1/2.2: B requests the
lease from the publisher, the publisher spins up or reuses it and returns the
URL, and B relays it without storing lease state. Directory-owned lease
setup/control and provider policy migration (#331) remains open, as do
resolver probe/failure repeat (#338), TLS naming (#339), stream migration
(#340), and the A/B/C end-to-end smoke (#341). The resolver local DNS (#329)
and SNI/Host local proxy (#330) consume the same `/_resolve` response shape.

## Rationale

The directory is the stable control point but not a lease store for published
names: keeping the lease at the publisher avoids stale URLs at B and lets a
resolving client trigger a lazy tunnel only when needed. Reusing the existing
per-gadget authenticated `/_agent` socket preserves the no-inbound-connection
constraint for both sides and requires no new directory port or credential.
Strict correlation, deadlines and fail-closed resolution keep a slow, broken or
hostile agent from blocking other resolutions or leaving a lease persistable by
accident.

## Alternatives rejected

- Store the returned endpoint in `endpoints` and serve it later: violates "no
  stored lease state on B" and would serve stale URLs across publisher
  restarts/rotations.
- Let the directory dial the publisher directly: both devices sit behind NAT;
  only the agent-opened control socket is reachable.
- Reuse the `command`/`command.ack` channel for lease requests: commands
  escalate by withdrawing an endpoint on missed ACKs, but no endpoint is
  stored here; a separate request/response broker avoids that mismatch and
  lets failures simply fail resolution closed.
- Always spawn a tunnel on manifest admission and call it on-demand: keeps
  idle tunnels and quota spend without a resolve; `onDemand` explicitly defers
  spawn until the directory asks.
- Return a local/private lease without the existing privacy gate: would leak
  private addresses to anonymous/other-gadget callers through a new path.

## Verification

Red commit (`234afd7`): Go compile failures for `cfg.Services[0].OnDemand
undefined` and `agent did not connect and admit before timeout`; Java `javac`
failed on missing `OnDemandLease*`, `ResolutionRoutes` constructor, timeout
constant and `resolution` fixture compile errors.

Green:

- Go: `go test ./... -count=1` all packages PASS; `gofmt -l .` empty; `go vet
  ./...` clean. Tests: `TestLoadAcceptsOnDemandService`,
  `TestRunOnDemandServiceDefersTunnelUntilLeaseRequestAndReusesEndpoint`
  (no spawn/register before request, reuse without respawn, missing service
  `not_found`, past deadline `unavailable`),
  `TestRunLeaseRequestFailsClosedWhenTunnelCannotStart`,
  `TestRunRejectsMalformedLeaseRequestFrameFailClosed`, CLI
  `TestRunOnDemandServiceAnswersDirectoryLeaseRequestLazily`.
- Java: `./test.sh --fast --parallel` -> 195 test classes passed; tests
  `OnDemandLeaseTest` (matching delivery, foreign/mismatched ignored, timeout,
  disconnect/replacement failure, slow sink does not block other gadgets,
  strict wire validation), `OnDemandLeaseResolutionTest` (on-demand JSON,
  no endpoint persistence across repeated resolves, source failure/expired/
  mismatched/legacy 404, local-only no request, privacy, stored endpoint
  precedence, audit generation), `OnDemandLeaseWiringTest` (live
  `RouterHandler` + real `/_agent` WebSocket + `lease.response` relay without
  storing; offline publisher 404). `./format.sh --check`,
  `python3 scripts/architecture_check.py` green.
- Coverage/gates: `./test.sh --coverage` -> 195 classes passed, lines
  89.4% >= 85.0%, branches 75.2% >= 70.0%, methods 93.9%; `./format.sh
  --check`, `scripts/architecture_check.py`, `scripts/use_case_svgs.py`,
  `scripts/ci_wiring_check.py`, `scripts/verify-ci-gates.sh`,
  `scripts/verify-agent-client.sh` and `scripts/test_presence.py
  origin/main HEAD` green; Go linux amd64/arm64 cross-builds green; wiki
  lint/links/log-index green. PR #347.
