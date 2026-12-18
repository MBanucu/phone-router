---
title: Go agent phone-unreachable behavior (#92)
description: "When the directory is unreachable the Go agent keeps tunnels serving, keeps rotating on the last admitted rotateBy/lease policy, queues endpoint changes without erroring, and on reconnect re-declares manifests and registers only the current endpoint with capped reconnect backoff."
status: accepted
date: 2026-12-18
tags: [agent, go, protocol, rotation, outage, reconnect]
type: decision
---

# Go agent phone-unreachable behavior (#92)

History: originally recorded as decision `0090` (duplicate number shared with [Go SSH ProxyCommand over resolved TCP candidates (#97)](0090-agent-ssh-proxy.md)); renumbered to `0116` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

Per-service lease deadlines now live on the client lifecycle instead of inside one WSS session.
After each admission the handshake seeds a per-service rotation deadline from the last admitted
`rotateBy`/lease timing (the same clock-skew fallback as #91). When that deadline arrives while the
directory is down, the replacement tunnel is still started make-before-break with the configured
provider, its endpoint is promoted and queued, and the old process group is retired. An endpoint
update observed offline (offline deadline rotation or a tunnel restart) is stored as the current
queued endpoint and is not reported as a registration error. Server command rotations remain bound
to their live session and ACK contract; deadline rotations use the client lifecycle context so they
complete across a control-socket drop.

On reconnect the agent repeats manifest admission for every enabled service and registers only the
latest current endpoint per service over the fresh session, never a retired endpoint; unchanged
live tunnels are not respawned. Offline endpoint changes and offline rotations are therefore
reconciled with the new lease generation on the first reconnect. If the directory stays down,
dial/retry continues with the existing exponential 1 s→30 s capped backoff plus jitter; the client
does not crash or spin, and reconnect/tunnel retry logs follow that capped cadence (no extra
per-attempt health log spam; offline endpoint changes log no registration error). Online deadline
rotation failures still close the session so `Run` reconnects, preserving #91 behavior.

Tests in `agent/client/unreachable_test.go` use a fake directory that can stop and restart on the
same loopback address: the tunnel stays alive during the outage, rotates when its lease deadline
passes offline, re-registers the post-rotation endpoint on restart (not the stale one), queues an
offline tunnel-death endpoint change without a registration error, and keeps retry delays capped
across a long outage before recovering. Decision 0115 remains otherwise in force.

Alternatives: gating rotation on an active WSS session (rejected: a phone outage would let the
public tunnel expire until the directory returns); keeping per-session deadline timers and
restarting them on reconnect (rejected: the last admitted policy must keep running offline);
registering every endpoint change as it happens or replaying a queue of stale endpoints on
reconnect (rejected: only the current endpoint is valid; stale registrations would flip the
directory backwards); logging every outage retry/health check (rejected: capped backoff cadence
already throttles logs and offline queueing should not emit error noise).
