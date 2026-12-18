---
title: Go agent heartbeats, deadline/command rotation and supervised orders (#91)
description: "The Go agent heartbeats admitted services every third of the lease window, rotates tunnels on the lease deadline or rotate-now command with ACK after registration, executes supervised provider orders in order, ignores skewed lease deadlines, and reconnects/re-registers live tunnels after heartbeat failures."
status: accepted
date: 2026-12-18
tags: [agent, go, protocol, heartbeat, rotation, commands]
type: decision
---

# Go agent heartbeats, deadline/command rotation and supervised orders (#91)

History: originally recorded as decision `0088` (duplicate number shared with [Go subscriber daemon, services cache file and handover ACK (#96)](0088-agent-subscriber-cache.md)); renumbered to `0115` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`agent/client` starts per-service heartbeat and deadline loops after admission. A heartbeat is
sent every third of the lease window as `{"type":"heartbeat","service":...,"generation":...,
"health":...}` with the admitted generation and `healthy` when a tunnel endpoint is registered
(otherwise `unhealthy`). The lease window comes from `rotateBy - now` when that is plausible (future
and at most 24 h), else from `Options.LeaseInterval` when set, else the server default 15 minutes.
A past or absurdly far `rotateBy` is treated as clock skew and falls back instead of spinning
rotation or heartbeat loops; negative `LeaseInterval`/`RotationTimeout` are rejected. The Java
server has no heartbeat ACK frame: a failed heartbeat write, a transport drop or a failed deadline
rotation fails the session so `Run` reconnects with backoff, re-admits manifests, re-registers live
tunnels under the new lease without respawning them, and reconciles server state. Pending rotation
attempts are cancelled on disconnect and retried from the fresh lease.

A `rotate-now` command or the lease deadline (`rotateBy`) starts a replacement tunnel with the
configured provider; a `supervise` command tries the phone's provider order in sequence, skipping
unsupported providers and moving to the next provider when a spawn, endpoint parse, upstream probe
or registration fails before the command deadline. The first attempt that registers a new endpoint
on the session is promoted, the new endpoint is written before `command.ack` (commands only;
deadline rotation has no ACK), and then the old tunnel process group is stopped. A failed command
rotation leaves the old tunnel running and sends no ACK so the server escalates at the deadline; a
failed deadline rotation triggers reconnect/reconcile. Replacement tunnels use the client lifecycle
context so they survive later control-socket reconnects; rotations are serialized per service and
do not hold the client lock during network or process I/O. `revoke` and `teardown` keep #90
behavior: disable the service, kill the process tree and send `command.ack`.

`Options` adds `LeaseInterval`, `RotationTimeout` and `Clock` for bounded tests and injected time.
Fake-directory/fake-tunnel tests cover heartbeat frames at one-third lease spacing, forced
`rotate-now` with the new register frame preceding `command.ack` and the old PID gone, deadline
rotation, supervised provider failover (failed `pinggy` then successful `serveo`) with old PID
retirement, reconnect after a heartbeat drop without respawning the live tunnel, and a skewed past
`rotateBy` not triggering rotation.

Alternatives: requiring a heartbeat ACK frame (rejected: the Java `/_agent` schema sends none;
liveness is detected by write/transport failure and deadline rotation failure); rotating by
reconnecting first (rejected: the command socket must stay up to ACK after the new registration,
and the fake-directory contract expects the replacement register on the active session); sending
`command.ack` before registering (rejected: the phone should only see an accepted rotation after
the new endpoint is live); treating a past `rotateBy` as an immediate deadline (rejected: clock
skew would spin rotations/connections); restarting tunnels instead of replacing the supervisor
attempt (rejected: make-before-break keeps the old tunnel serving until the replacement registers).
