---
title: Merge queue readiness, verify shard gating and personal-repo blocker (#284)
description: "Add merge_group readiness to required workflows, gate verify-classes and all four verify shards plus quality gates as required checks without weakening strict up-to-date protection, and record the exact GitHub API blocker preventing merge queue activation on this personal-account public repository."
status: accepted
date: 2026-12-19
tags: [ci, merge-queue, branch-protection, verify, fail-closed]
type: decision
---

# Merge queue readiness, verify shard gating and personal-repo blocker (#284)

Epic 9 (#279) proposed enabling a GitHub merge queue to remove repeated
"branch out of date" CI reruns on a busy `main`. Merge queue activation is
**blocked by GitHub on this repository**, not by workflow code.

## Exact blocker

`MBanucu/phone-router` is a **public repository owned by a personal user
account** (`owner.type == "User"`). GitHub merge queues are available only
for public repositories owned by an organization, or private repositories
owned by organizations on GitHub Enterprise Cloud. Attempting to create the
repository ruleset rule through the REST API:

```
gh api -X POST repos/MBanucu/phone-router/rulesets \
  --input merge-queue-ruleset-probe.json
```

with a `merge_queue` rule (`merge_method: SQUASH`, `grouping_strategy:
ALLGREEN`, `check_response_timeout_minutes: 30`, `max_entries_to_build: 5`,
`max_entries_to_merge: 5`, `min_entries_to_merge: 1`,
`min_entries_to_merge_wait_minutes: 0`) returned HTTP 422:

```json
{"message":"Validation Failed","errors":["Invalid rule 'merge_queue': "],"documentation_url":"https://docs.github.com/rest/repos/rules#create-a-repository-ruleset","status":"422"}
```

Classic branch protection has no `merge_queue` field in the REST or GraphQL
API (`BranchProtectionRule` exposes `requiresStrictStatusChecks`,
`requiredStatusCheckContexts` and related fields only), and the GitHub UI
does not offer "Require merge queue" for a personal-account repository.
`GET /repos/MBanucu/phone-router/rulesets` remains empty. No ruleset or
protection change was made that could bypass checks.

Because there is no merge queue, the strict up-to-date protection is **kept
enabled (`strict: true`)**. Removing strict without a merge queue would
weaken the guarantee that a pull request is tested against current `main`,
so it was rejected. Unblocking queue activation requires moving the
repository to an organization (owner decision) or GitHub changing plan
availability for personal repositories.

## What changed now

The workflow half is ready and fail-closed so enabling the queue later only
needs the repository setting:

- `.github/workflows/build.yml`, `quality.yml` and `conventional-commits.yml`
  add the `merge_group` trigger. `dorny/paths-filter` v4.0.3 supports
  `merge_group`; the `changes` decision emits `code=true` for every non-PR
  event (including `merge_group` and `push`), so queue runs always execute
  full CI rather than a docs-only skip. `test-presence` runs for both
  `pull_request` and `merge_group`, falling back to
  `github.event.merge_group.base_sha` / `head_sha`. `conventional-commits`
  reports success with a notice on `merge_group` because GitHub synthesizes
  queue commits and the PR title/commits were already validated on
  `pull_request`.
- `verify` sets `name: verify (${{ matrix.shard }})` so required check
  contexts are stable (`verify (local)`, `verify (coverage)`,
  `verify (coverage-trend)`, `verify (rotation)`) instead of embedding the
  whole script list. `verify-classes` and `verify` now use the same
  docs-only pattern as `test`/`build`: `if: ${{ always() }}` at job level,
  a skip-notice step that reports success when `code == 'false'`, and every
  heavy step gated on `code != 'false'` (a failed `changes` job still runs
  full CI fail-closed, and a missing artifact fails `verify`).
- Required checks on `main` were updated through the REST branch-protection
  API (`PATCH /repos/MBanucu/phone-router/branches/main/protection/required_status_checks`,
  `strict: true` unchanged) to require the existing seven contexts
  (`conventional-commits`, `build`, `test`, `format`, `architecture`,
  `test-presence`, `wiki`) plus `gates`, `agent`, `verify-classes` and all
  four `verify (...)` shards: 14 required contexts from the GitHub Actions
  app (`app_id: 15368`). `enforce_admins`, no force-push/deletion and
  required conversation resolution remain enabled.
- `scripts/ci_wiring_check.py` enforces the `merge_group` triggers, stable
  verify shard name, `needs`/`always()`/skip-notice/heavy-step gating for
  all four required build jobs, `test-presence` merge-group fallback, and
  the conventional-commits merge-group success notice.
  `scripts/verify-ci-gates.sh` self-tests each bad fixture (missing
  `merge_group`, renamed verify job, missing dependency/skip/always/gate,
  broken test-presence condition and removed conventional notice).

Measured timings: merge queue was never active, so a merge-queue before/after
cannot be quoted. On PR #310 (run `50412353979`/`50412353983`, 2026-12-19)
the gated verify jobs reported `verify-classes` 15s, `verify (local)` 50s,
`verify (coverage)` 45s, `verify (coverage-trend)` 14s and
`verify (rotation)` 20s (longest shard 50s), with `test` 1m6s, `build` 41s,
`format` 12s, `architecture` 4s, `test-presence` 6s, `wiki` 5s, `gates` 17s
and `agent` 20s; Epic 9 baseline (#279) measured the serial `verify` job at
5m14s-6m42s, `test` ~1m50s and `build` ~30s. The verify shards are now
required, so failures block merge rather than only being visible.

Alternatives rejected: deleting `strict` without a queue (weakens required
up-to-date checks), creating an inert `merge_group`-only ruleset without
merge queue (does not change reruns), removing verify shards from gating
(the opposite of this task), adding third-party Kodiak/Mergify automation
with extra repository write access (requires a separate owner decision and
secrets), and moving the repository to an organization (owner action, not
repository code).
