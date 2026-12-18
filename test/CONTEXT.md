# test — JVM tests and CI fixtures

One job: Android-free Java test classes and fixture runners that verify core,
wiring and protocol behavior without an emulator.

## Inputs
- Working: core sources in
  `../app/src/dev/mbanucu/phonerouter/core/**/*.java` (Android-free) and
  Android wiring sources under `../app/src/dev/mbanucu/phonerouter/`.
- Reference (every run): `../docs/wiki/workflow.md`,
  `../docs/wiki/architecture.md`, `../docs/CLEAN_CODE.md`.
- Helpers: `dev/mbanucu/phonerouter/core/sql/SqliteCliDatabase.java` drives
  real SQLite through the `sqlite3` CLI; `ForwarderTestSupport`,
  `MdnsAdvertisementTestSupport`, `TestWebSocketClient` provide fakes.

## Process
- Mirror core packages under `dev/mbanucu/phonerouter/core/<area>/`; Android
  wiring tests sit under `dev/mbanucu/phonerouter/`.
- Plain Java 17 with no JUnit or external deps: each `*Test.java` is a `main`
  class with assertions, compiled/run by `../test.sh`; the single-JVM runner
  `dev.mbanucu.phonerouter.TestRunner` invokes mains reflectively after the
  isolation audit, and `../scripts/test_compile.py` caches compiled classes
  incrementally under `../out/test-cache/`. Tests must not call `System.exit`,
  add shutdown hooks, mutate process-wide properties/defaults or hold mutable
  static fields (single-JVM isolation audit fails closed). `../scripts/test_selector.py`
  provides `--only` class/package/glob selection and `--affected` git-diff
  mapping; partial modes fail closed and refuse coverage.
- `*Verify.java` classes are fixture runners excluded from `*Test.java`
  discovery and invoked by the matching `../scripts/verify-*.sh` script.
- Every `app/src` production change needs a substantive added non-comment line
  in a same-package `*Test.java` change (`../scripts/test_presence.py`);
  unrelated packages and `*Verify.java` do not satisfy it. Docs/tooling PRs
  carry `no-test-required` only when no testable behavior changed.

## Outputs
- Test/fixture pass or fail exit status; compiled cache under
  `../out/test-cache/`; with `./test.sh --coverage` (CI default) JaCoCo report
  and summary under `../out/coverage/` (line >= 85%, branch >= 70%).

## Check
Run from repo root: `./test.sh` (full `*Test.java`, fast local default),
`./test.sh --coverage` (full suite + coverage gate), `./test.sh --fast --only
<pattern>` / `--affected` for partial iteration (see `fast-tests` skill),
`./format.sh --check` (formats app/src and test Java), and
`python3 scripts/architecture_check.py`. CI `verify` runs the deterministic
`*Verify.java` fixtures through their scripts; live ones exit 77 when absent.
