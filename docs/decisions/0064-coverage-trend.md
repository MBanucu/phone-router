---
title: Coverage trend history and delta (#192)
description: "Main pushes append date, commit, line% and branch% to history.csv on the orphan coverage-history branch; the step summary shows a mermaid xychart line trend of the last 30 points and PRs show delta vs latest main."
status: accepted
date: 2026-12-18
tags: [coverage, ci, testing]
type: decision
---

# Coverage trend history and delta (#192)

History: number `0064` was also used by [Process-runner abstraction for tunnel binaries (T3.1.1)](0104-process-runner.md), recorded alongside this decision; that record was renumbered to `0104` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`scripts/coverage_history.py` owns the history CSV (`date,commit,line_percent,branch_percent`): `append` adds one row from a JaCoCo CSV, `trend` renders a mermaid `xychart-beta` line chart of the last 30 rows, and `delta` compares the current report with the latest row. `scripts/coverage_summary.py` takes an optional `--history <csv>` and adds the trend chart plus `Delta vs main (<commit>, <date>): lines ... pp, branches ... pp` to the summary.

CI keeps history on the orphan branch `coverage-history` in `history.csv`. The `test` job fetches that branch (read-only) so PRs and main runs render the trend and delta; on a main push it also appends the current row to its local copy before rendering the summary. A separate `coverage-history` job runs only for `push` on `refs/heads/main`, holds the only `contents: write` permission, downloads the `coverage-report` artifact, appends the row to the branch in a temporary worktree (creating the orphan branch on first run) and pushes it. PRs never write history. `scripts/verify-coverage-trend.sh` checks the append, the 30-point trend chart, the delta line and the workflow guards.

Alternatives: committing history to `main` (rejected: merge conflicts and noisy diffs on every push); keeping history only in workflow artifacts (rejected: artifacts expire); an external metrics service (rejected: zero external dependencies and no extra credentials).
