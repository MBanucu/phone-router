---
title: Process-runner abstraction for tunnel binaries (T3.1.1)
description: "ProcessRunner spawns a tunnel binary, captures merged output, parses its endpoint, kills it, restarts it on unexpected death and reports a missing binary as a state."
status: accepted
date: 2026-12-18
tags: [tunnel, runner, process, supervision]
type: decision
---

# Process-runner abstraction for tunnel binaries (T3.1.1)

History: originally recorded as decision `0064` (duplicate number shared with [Coverage trend history and delta (#192)](0064-coverage-trend.md)); renumbered to `0104` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.tunnel.ProcessRunner` supervises one external tunnel binary for the provider runners #60-#63. It takes a `ProcessRunnerConfig` (`command`, `maxRestarts`, `restartDelay`) and an `EndpointParser`; `start()` spawns the command with merged stdout/stderr, captures at most the last 200 output lines in `output()`, and feeds each line to the parser. The first parsed address becomes `endpoint()` and moves the state from `STARTING` to `RUNNING`; later lines are still captured but no longer parsed.

`ProcessState` is `STARTING`, `RUNNING`, `BINARY_MISSING`, `FAILED` or `STOPPED`. A spawn `IOException` (for example an absent binary) sets `BINARY_MISSING` instead of throwing. An unexpected process exit clears the endpoint, sets `STARTING` and respawns after `restartDelay`, up to `maxRestarts` times; once the budget is spent the state becomes `FAILED`. `stop()` kills the process forcibly, clears the endpoint, sets `STOPPED` and joins the supervisor; it is safe at any time and idempotent. `awaitReady(timeout)` waits until the state leaves `STARTING` and returns true only when `RUNNING`.

Alternatives: each provider runner calling `ProcessBuilder` itself (rejected: output capture, endpoint parsing, death restarts and missing-binary handling would be copied into every runner); throwing when the binary is absent (rejected: the brief asks for a graceful "binary missing" state so the supervisor can show it or fail over); unbounded output capture (rejected: a long-running client would grow memory without limit); unlimited restarts (rejected: a broken command would spin forever, so `FAILED` stops it and lets failover take over). Tests in `ProcessRunnerTest` drive real `sh` scripts as fake tunnel processes.
