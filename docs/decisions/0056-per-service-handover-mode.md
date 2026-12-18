---
title: Per-service handover mode (T2.3.4)
description: "Handover state machine honors the service route's handoverMode: ack-barrier waits for ACKs, overlap-timer retires at the deadline, immediate retires at start."
status: accepted
date: 2026-12-18
tags: [handover, protocol, agent]
type: decision
---

# Per-service handover mode (T2.3.4)

History: number `0056` was also used by [HMAC-signed webhook event POST (T2.4.1)](0102-webhook-hmac.md), recorded alongside this decision; that record was renumbered to `0102` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`HandoverStart` carries the service route's `HandoverMode` (`ACK_BARRIER`, `OVERLAP_TIMER`, `IMMEDIATE` from `core.registry.HandoverMode`), so the pure `core.handover.HandoverStateMachine` applies the policy per service. This extends [0101](0101-handover-state-machine.md).

- `ACK_BARRIER`: the existing barrier. The old endpoint dual-serves until all required subscribers ACK, then retires at `min(lastAck + drainGrace, ackDeadline)`, or at `ackDeadline` with the missing subscribers listed.
- `OVERLAP_TIMER`: the old endpoint dual-serves for a fixed window and retires at `ackDeadline` regardless of ACKs. ACKs sent during the window are still recorded for `activeSessionsOnOld` and missing-subscriber reporting, but they never shorten the overlap.
- `IMMEDIATE`: the old endpoint retires at `startedAt`; the barrier is skipped, and ACKs return `RETIRED`.
- `LEAK` and `REVOKE` skip the barrier and retire immediately in every mode.

Alternatives: adding a separate overlap duration field (rejected: `ackDeadline` already bounds the overlap window, so callers pass one fewer value); treating `OVERLAP_TIMER` as `ACK_BARRIER` with an empty required set (rejected: that would retire after the short drain grace, not at the overlap deadline); dropping ACKs entirely in `OVERLAP_TIMER` (rejected: `activeSessionsOnOld` and missing ACKers stay useful for logs).
