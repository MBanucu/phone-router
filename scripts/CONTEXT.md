# scripts — gates, verifiers and CI helpers

One job: repository checks and deterministic/live verifiers that gate and
exercise phone-router; no product code.

## Inputs
- Reference (every run): `../docs/wiki/workflow.md`,
  `../docs/wiki/architecture.md`, `../.github/workflows/`.
- Working: sources/tests in `../app/`, `../agent/`, `../test/`,
  `../config/`, fixtures under `test/`.

## Process
- Wiki/docs gates: `wiki_lint.py` (wiki, state, decisions, log and folder
  contracts), `wiki_log_index.py` (generate/check gitignored log index).
- Quality gates: `architecture_check.py` (core Android-free),
  `test_presence.py` (test presence), `use_case_svgs.py` (SVG use cases),
  `ci_wiring_check.py` (pinned/audited Node24 workflow actions, verifier wiring/exclusions,
  fail-closed docs-only path filter gating and required-check skip notices).
- Test speed: `test_selector.py` (full/`--only`/`--affected` fail-closed
  selection), `test_compile.py` (content-hash incremental compile cache under
  `../out/test-cache/` with full fallback), `test_isolation_audit.py`
  (single-JVM isolation guard) alongside `TestRunner.java` and `../test.sh`.
- Coverage: `coverage_gate.py`, `coverage_summary.py`, `coverage_history.py`
  for `../test.sh --coverage` (local opt-in, CI default), CI history branch
  and summaries.
- Verifiers: `verify-*.sh` + `verify-*.py`; deterministic ones run in CI
  `verify` matrix shards using `*Verify.java` fixtures after
  `verify-compile-core.sh` compiles core once, and pass the prebuilt classes
  directory as `PHONE_ROUTER_CORE_CLASSES` (validated fail-closed by
  `verify-java.sh`, which compiles only fixture sources; unset local runs
  compile core themselves). Live/network ones are explicitly excluded and exit
  77 when an external binary is absent; never exit 0 as a skip.
  `verify-smoke.sh` runs Epic 7 loopback (`SmokeVerify`, fake tunnel, daemon,
  dummy HTTP). `verify-publish-resolve-connect.sh` runs the Epic 10
  smoke (Java `PublishResolveConnectVerify`, registrar, resolver DNS,
  local-proxy, on-demand fake tunnel). `verify-ci-gates.sh` self-tests gates
  with good/bad inputs, including `check_install_script` for `install.sh`
  same-signing/downgrade/backup/wipe checks with fake adb/apksigner/aapt. Verify scripts and fixtures use bounded condition waits
  with named poll intervals, not fixed numeric sleeps; `verify-coverage-trend`
  uses a deterministic JaCoCo fixture while `verify-coverage` keeps the real
  `./test.sh --coverage` gate (decisions 0129/0139, gated by
  `ci_wiring_check.py`).
- Helpers: `ngrok-agent.sh` validates/dry-runs/runs the external ngrok control
  plane without storing/printing tokens; `load_test.sh` checks phone server
  connection cap via adb; `verify-release-variant.sh` checks release/debug
  APKs.

## Outputs
- Exit codes and messages (gates fail closed); generated artifacts under
  `../out/coverage/`, `../out/phone-router*.apk` for build/release checks.
- `wiki_log_index.py` writes gitignored `../docs/wiki/log/_index.md`; no
  script writes tracked docs except via explicit commands.

## Check
Run from repo root: `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`,
`python3 scripts/ci_wiring_check.py`, `./scripts/verify-ci-gates.sh`,
and `./format.sh --check && ./test.sh` for the code gates.
CI `quality` runs format/architecture/test-presence/wiki/gates; `verify` runs
all deterministic `verify-*.sh` scripts; live scripts stay excluded.
