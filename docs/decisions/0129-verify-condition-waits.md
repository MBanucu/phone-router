---
title: Verify-script condition waits and shortened deadlines (#283)
description: "Audit deterministic and live verify scripts and fixtures for fixed sleeps and fixed-duration waits, replace them with bounded condition waits, shorten artificial rotation/command deadlines, use a deterministic JaCoCo fixture in verify-coverage-trend, and gate fixed numeric sleeps in ci_wiring_check."
status: accepted
date: 2026-12-18
tags: [ci, performance, verification, testing, gates]
type: decision
---

# Verify-script condition waits and shortened deadlines (#283)

Epic 9 (#279) measured the `verify` matrix shards after #280/#281: `rotation`
was the wall-clock long pole at ~1m55s because `RotationLiveVerify` forced a
2-minute tunnel lifetime and waited for the 85% acquire deadline (~1m42s), and
`coverage-trend` was ~1m28s because `verify-coverage-trend.sh` reran the full
`./test.sh` suite only to obtain a JaCoCo report. This decision supersedes the
verification timing details of [supervised tunnel rotation](0070-rotation-loop.md)
and complements [parallel verify shards](0125-parallel-verify-shards.md).

Changes:

- `RotationLiveVerify` forces a 5-second provider lifetime (acquire at 85% =
  4.25s) with a 30s timeout and asserts `elapsed >= dueAt - startedAt` instead
  of a hardcoded 100s minimum, preserving zero failed resolves/fetches, the
  replacement tunnel running, the old tunnel stopped, generation >= 2 and the
  cleared fallback. `scripts/verify-rotation.sh` keeps the same loop coverage
  in ~5s of wall clock instead of ~106s.
- `scripts/verify-coverage-trend.sh` uses a deterministic JaCoCo CSV fixture
  and keeps every append/trend/delta/workflow assertion. The real coverage
  report and coverage gate still run in the `test` job and
  `scripts/verify-coverage.sh`; `verify-coverage-trend` no longer reruns the
  JVM suite. `scripts/ci_wiring_check.py` fails if `verify-coverage-trend.sh`
  calls `./test.sh` or if `verify-coverage.sh` stops calling it.
- `verify-command-channel.py` replaces `time.sleep(0.95)` / `time.sleep(0.9)`
  with bounded condition polling: the fixture exposes `lastSweepAt`, and the
  script waits until the sweeper passed the command deadline (ACK case) or
  until the endpoint is withdrawn and the command is escalated (no-ACK case).
  Command deadlines are 400ms instead of 600/500ms.
- `SupervisedModeVerify` replaces `sleepPast(deadline)` with a condition wait
  for the sweeper's `lastSweepMillis >= deadline`, shortens the ACKed order
  deadline from 1500ms to 500ms, and names all poll intervals.
- `verify-handover.py` replaces the fixed 100ms post-close sleep with a
  condition wait on the new `/_verify/subscribers` fixture route until the
  subscriber count reaches 0 (5s timeout).
- Live `CloudflaredLiveVerify`, `SupervisorLiveVerify` and
  `SshRunnersLiveVerify` replace fixed 2s retry sleeps and attempt counts with
  a 40s deadline condition loop polling every 500ms; success is detected
  earlier and timeout still fails closed.
- `FailoverLiveVerify` uses a named `POLL_MILLIS` constant in its existing
  deadline loop; `load_test.sh` drops its fixed 0.3s settle sleep. Shell
  `verify-*.sh` `sleep 0.1` uses are polling intervals inside bounded `while`
  loops with timeout counters; the fake cloudflared `sleep 300 &` is a
  long-lived child process, not a wait.

`scripts/ci_wiring_check.py` `check_verify_waits` fails closed on fixed numeric
`Thread.sleep(<literal>)` in `*Verify.java` and `time.sleep(<literal>)` in
`scripts/verify-*.py`, requiring named poll intervals inside condition waits;
`scripts/verify-ci-gates.sh` self-tests those bad fixtures plus the
coverage/coverage-trend `./test.sh` wiring.

Local phone measurements before/after this change: `verify-rotation.sh`
106s -> 10s, `verify-coverage-trend.sh` 545s -> 1s (the old value was the full
`./test.sh` run on the phone). CI shard timings are quoted in the PR.

Alternatives rejected: keeping the 2-minute lifetime because a 5-second
lifetime exercises the same 85% acquire formula, dual-serve, flip, handover
and retirement paths; using `time.sleep(deadline - now)` in verify scripts
because it stays timing-sensitive under load; dropping
`verify-coverage-trend` assertions or its workflow guards because the fixture
path still exercises the same append, trend, delta and workflow checks; and
letting fixed sleeps recur without a gate because the Epic 9 bottleneck came
from exactly those waits.
