---
title: Fast iterative test.sh with single-JVM runner, compile cache and partial modes (#303)
description: "Run all *Test classes in one audited JVM, compile changed sources incrementally under out/test-cache, add --fast/--only/--affected/--parallel modes fail-closed, and keep coverage opt-in locally while CI defaults to ./test.sh --coverage with the gate preserved."
status: accepted
date: 2026-12-18
tags: [tests, tooling, coverage, ci]
type: decision
---

# Fast iterative test.sh with single-JVM runner, compile cache and partial modes (#303)

History: originally numbered 0137, renumbered to 0138 after #304 claimed 0137
with the Status polish decision, then to 0139 after #305 claimed 0138 with the
Settings screen decision on main.

Epic 9 (#303) shortens iterative JVM test time on the phone while keeping the
full suite, coverage gate and CI fail-closed.

- `test/dev/mbanucu/phonerouter/TestRunner.java` runs selected `*Test` `main`
  methods in one Java process via reflection, printing `== <class>`, failing
  fast with the class stack trace, and preserving each test's `PASS` line.
  Single-JVM isolation is audited before every run by
  `scripts/test_isolation_audit.py`, which rejects `System.exit`, shutdown
  hooks, process-wide `System` property / `Locale` / `TimeZone` default
  mutations and mutable static fields in `*Test.java`; no production static
  mutable state was found and `System.setOut`/`setErr` tests restore streams
  in `finally`. `ProcessRunnerTest` now waits for its descendant pid file
  before reading it, fixing a race exposed by parallel shards.
- `scripts/test_compile.py` keeps compiled core and test classes in
  `out/test-cache/` with a SHA-256 source manifest plus declared type names.
  Unchanged sources print `compile: cached`; changed sources and their
  symbol-matched dependents compile incrementally after removing stale outputs
  for changed types; source deletions or an incremental javac failure fall
  back to a clean full compile fail-closed. Missing/corrupt manifests or
  missing class markers force a full compile.
- CLI modes in `test.sh`: local default and `--fast` run without JaCoCo
  agent/report/gate; `--only <pattern>` (repeatable) selects classes, simple
  names, package/area segments or globs fail-closed on zero matches;
  `--affected` maps git diff against `origin/main` (fallback `main`) plus
  untracked files to mirror-package/reference-matching tests and fails closed
  on no changes, docs-only/unmapped code, or empty selection;
  `--parallel [N]` / `-j N` / `--jobs N` splits selected classes into 1..64
  single-JVM shards (default CPU count), failing closed on invalid counts or a
  failed shard. `--only`/`--affected` cannot combine with each other or with
  coverage.
- Coverage is local opt-in with `--coverage` and the CI default (`CI=true`
  enables it automatically; the workflow and `scripts/verify-coverage.sh`
  pass `./test.sh --coverage`, enforced by `scripts/ci_wiring_check.py`).
  `--fast` and `--coverage` conflict exits 2. Parallel coverage shards write
  separate JaCoCo exec files, merge them with the pinned JaCoCo CLI, and fail
  closed on missing shard data before report/summary/gate.
- Measurements on the phone (Termux): baseline old `./test.sh` on 176 classes
  (commit 6055b71) = 691 s; after on 80e9954 + this change (180 classes)
  fresh full compile + single-JVM default = 279 s (82 s compile, ~197 s
  cached), `--fast --only JsonDepthTest` = 1 s, `--fast --parallel 8` = 171 s
  under phone CPU contention, `--coverage --parallel 8` = 122 s and full
  cached `./scripts/verify-coverage.sh` (`./test.sh --coverage` single JVM) =
  203 s with gate green (lines 89.9%, branches 76.3%). CI keeps full
  `--coverage`.

Alternatives considered: keeping one JVM per test class with JaCoCo append
(slow startup/instrumentation every class), full `javac` every run (82 s even
for a one-line test edit), a persistent Gradle/JUnit toolchain (forbidden
zero-dependency stack), defaulting coverage off in CI (rejected: weakens the
fail-closed gate), and silently skipping zero-match `--only`/`--affected`
selections (rejected: vacuous pass).

Adds `.agents/skills/fast-tests/SKILL.md` and routes it from `AGENTS.md` for
partial iteration; full suite remains required before PR evidence.
