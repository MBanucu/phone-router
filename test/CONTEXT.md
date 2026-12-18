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
  class with assertions, compiled/run by `../test.sh` with JaCoCo.
- `*Verify.java` classes are fixture runners excluded from `*Test.java`
  discovery and invoked by the matching `../scripts/verify-*.sh` script.
- Every `app/src` production change needs a substantive added non-comment line
  in a same-package `*Test.java` change (`../scripts/test_presence.py`);
  unrelated packages and `*Verify.java` do not satisfy it. Docs/tooling PRs
  carry `no-test-required` only when no testable behavior changed.

## Outputs
- Test/fixture pass or fail exit status; JaCoCo report and summary under
  `../out/coverage/` from `../test.sh` (line >= 85%, branch >= 70%).

## Check
Run from repo root: `./test.sh` (all `*Test.java` + coverage gate),
`./format.sh --check` (formats app/src and test Java), and
`python3 scripts/architecture_check.py`. CI `verify` runs the deterministic
`*Verify.java` fixtures through their scripts; live ones exit 77 when absent.
