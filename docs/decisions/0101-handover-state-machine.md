---
title: Handover state machine (T2.3.2)
description: "Pure ACK-barrier state machine: required-set snapshot, ACK collection, deadline, drain grace, and leak/revoke skip."
status: accepted
date: 2026-12-18
tags: [handover, protocol, agent]
type: decision
---

# Handover state machine (T2.3.2)

History: originally recorded as decision `0055` (duplicate number shared with [SSE events variant with short-lived ticket (T2.2.6)](0055-events-sse-ticket.md)); renumbered to `0101` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.handover.HandoverStateMachine` is a pure, I/O-free state machine for one endpoint handover. `HandoverStart` carries the opening facts: handover id, service, old/new generation, reason (`ROTATION`/`FAILOVER`/`LEAK`/`REVOKE`), start time, ACK deadline, drain grace, and the starting subscriber list (`HandoverSubscriber` with `SubscriberKind` ACK_CAPABLE/PULL_ONLY and `SubscriberPresence` CONNECTED/OFFLINE). The required set is a snapshot at start of only connected ACK-capable subscribers; offline subscribers and pull-only browsers never enter it, and `subscriberJoined` ignores mid-handover joiners (they get the new snapshot and are not added).

`acknowledge(subscriberId, activeSessionsOnOld, now)` records an applied ACK; `AckOutcome` distinguishes `RECORDED`, `DUPLICATE` (first ACK wins), `NOT_REQUIRED` (pull-only, offline, or mid-joiner), and `RETIRED`. Time is an explicit argument to every transition, so the machine has no clock or timer.

States are `AWAITING_ACKS` until all required ACKs arrive, then `DRAINING`; retirement happens at `min(lastAck + drainGrace, ackDeadline)`, or at `ackDeadline` with the still-missing subscribers listed. A `LEAK` or `REVOKE` handover skips the barrier and starts `RETIRED` immediately. `retirement(now)` returns the decision (`retiredAt`, `missingSubscribers`, ACKs, and summed `activeSessionsOnOld`) once retired.

Alternatives: embedding a clock/timer (rejected because callers own scheduling and tests stay deterministic); treating the last ACK as immediate retirement (rejected: the short drain grace lets in-flight requests finish); adding mid-handover joiners to the barrier (rejected: they already receive the new snapshot); letting pull-only/offline subscribers block (rejected by the handover policy in [0003](0003-handover-policy.md)). Transport and registry wiring land in #52.
