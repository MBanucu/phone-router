---
title: Coverage trend all-point history table and delta fix (#313)
description: "Render every coverage history point with date, commit, line and branch labels in a table alongside the chart, use unique date+commit x-axis labels and data-fitted y-axis bounds, exclude the current commit from the delta, and test the package table headers."
status: accepted
date: 2026-12-19
tags: [coverage, ci, summary, trend, fail-closed]
type: decision
---

# Coverage trend all-point history table and delta fix (#313)

Run `50413697264` (main push `2e54449`) rendered a coverage trend chart with
30 identical `2026-12-18` x-axis labels (all main history rows shared one
date), a flat 0-100 line that hid the point, and
`Delta vs main (2e54449, 2026-12-18): lines +0.0 pp, branches +0.0 pp`
because the workflow appended the current commit to its local history
before rendering the delta, so the delta compared the current row with
itself. The package table already carried headers; it is now asserted by
the verifier so a summary edit cannot silently drop them.

## What changed

- `scripts/coverage_history.py` renders the trend chart over all history rows
  by default (explicit `trend <csv> [limit]` still slices) with unique
  `date commit[:7]` x-axis labels and a 5-point padded y-axis range fitted to
  the data, then renders an all-points history table with
  `Date | Commit | Line percent | Branch percent` headers and labeled
  percentages for every row.
- `scripts/coverage_summary.py` accepts `--current-commit <commit>` and
  excludes that commit from the delta base (`render_delta`). Blank or
  control-character commits fail closed; unknown/duplicate options fail
  closed with usage. `.github/workflows/build.yml` passes
  `--current-commit "$GITHUB_SHA"`, so main pushes compare with the previous
  main history row while PRs still compare with latest main.
- Package and trend table cells escape `|`; package table headers
  (`Package | Line percent | Branch percent | Method percent`) stay in place.
- `scripts/verify-coverage-trend.sh` covers all 35 fixture points in both
  chart labels and history rows, unique date+commit labels, heterogeneous
  delta (`+10.0 pp`, not `+0.0`), and both table header rows;
  `scripts/verify-ci-gates.sh` self-tests blank current commit and unknown
  summary options.

Alternatives rejected: keeping the 30-point or chart-only trend (drops
history points and cannot label individual line/branch values); making the
x-axis unique only by row index (hides which commit a point is); leaving
delta vs the current row for main pushes (always `+0.0`); storing history
only as chart syntax (loses the readable per-point labels).
