---
title: Coverage gate in test.sh and CI (#189)
description: "test.sh fails when JaCoCo line coverage < 85% or branch coverage < 70%; the summary adds a per-package method table and mermaid bar chart, and CI keeps the HTML report artifact even on failure."
status: accepted
date: 2026-12-18
tags: [coverage, ci, testing]
type: decision
---

# Coverage gate in test.sh and CI (#189)

History: number `0062` was also used by [Handover wiring to events and registry flip/retire (T2.3.3)](0103-handover-wiring.md), recorded alongside this decision; that record was renumbered to `0103` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`scripts/coverage_gate.py` sums the JaCoCo CSV LINE and BRANCH counters and exits non-zero with `FAIL: line coverage ... < ...` and/or `FAIL: branch coverage ... < ...` when coverage is below the thresholds. The thresholds are 85% for lines and 70% for branches; both constants sit at the top of the script so the gate ratchets up as coverage improves.

`./test.sh` runs the gate after printing the coverage summary, so a low-coverage change fails the local test run and the CI `test` job. The summary from `scripts/coverage_summary.py` includes totals, a per-package table with line, branch and method percent, and a mermaid `xychart-beta` bar chart of overall line, branch and method coverage. CI publishes that summary to the job step summary and uploads `out/coverage/` (including the HTML report) even when the gate fails. `scripts/verify-coverage.sh` checks the artifacts and summary fields, runs the gate on the real report, and verifies that a low-coverage fixture is rejected.

Alternatives: a JaCoCo Gradle verification rule (rejected: the repo has no Gradle and the report comes from the JaCoCo CLI); per-package thresholds (rejected: the issue sets global line and branch minimums and package sizes vary); a trend-over-time graph (left as follow-up: it needs history storage).
