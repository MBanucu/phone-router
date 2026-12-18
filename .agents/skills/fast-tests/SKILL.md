---
name: fast-tests
description: Run partial phone-router JVM tests quickly with ./test.sh --only/--affected/--fast/--parallel while keeping full-suite and coverage rules fail-closed. Use for iterative red/green edits, focused classes/packages/areas, or affected tests; do not use it to replace full verification before a PR.
---

# Fast tests

`./test.sh` runs all `*Test.java` classes in one JVM through
`test/dev/mbanucu/phonerouter/TestRunner.java`, compiles core and test sources
incrementally under `out/test-cache/`, and audits tests for single-JVM
isolation before every run. Partial modes fail closed: an empty selection,
unknown argument or zero-match pattern exits non-zero.

## Partial iteration

Run only selected classes, packages/areas or fnmatch-style globs:

```sh
./test.sh --fast --only JsonDepthTest
./test.sh --fast --only core.json
./test.sh --fast --only core.ngrok
./test.sh --fast --only 'core.events.*Test'
./test.sh --fast --only RoutesViewModelTest --only RouteEditorViewModelTest
```

- `--only <pattern>` matches a fully-qualified class, a simple class name, a
  package/area (`core`, `core.http`, `ngrok`, `ui`) or a glob against the class
  name/package. Repeat it to union selections.
- `--affected` maps `git diff` against `origin/main` (fallback `main`) plus
  untracked files to mirror-package/reference-matching test classes. A core
  production change selects its package tests and tests mentioning the class;
  test helper changes select same-package/referencing tests; `test.sh` and
  `scripts/test_*` changes select all tests. Docs-only or unmapped changes fail
  closed with no silent empty pass.
- `--fast` skips JaCoCo, report, summary and the coverage gate. Local runs do
  this by default; incremental compile reuse (`compile: cached`) makes repeated
  focused runs fast. A small edit compiles only changed sources and their
  dependents; deletions fall back to a clean full compile fail-closed.
- `--parallel` (CPU count) or `--parallel N` / `--jobs N` splits the selected
  classes into N single-JVM shards. Use it for wider subsets or full local
  passes; partial modes stay single-shard only when omitted.

Typical loop: red with `--fast --only <Test>`, green with the same focused
command, then `--fast --affected` for nearby tests.

## When a full run is required

Before committing or opening a PR, run the full suite (`./test.sh` or
`./test.sh --fast --parallel` locally). Do not report partial `--only` or
`--affected` output as PR evidence. Run `./test.sh --coverage` when changing
coverage/CI wiring or when you need the local line >= 85% / branch >= 70%
gate; `--coverage` refuses partial selections. CI runs the full suite with
`--coverage` (and `CI=true` defaults coverage on), so coverage stays
fail-closed in CI while local default iteration skips the report/gate.
