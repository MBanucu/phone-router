# Workflow

- One small issue at a time, in order: epic > milestone > task sub-issues.
  Implementer: freebuff (DeepSeek) on the phone; Muse reviews and merges.
- Fresh context per issue: driver sends `/new` in freebuff before each new
  issue. AGENTS.md is re-injected every run anyway; /new drops accumulated
  context. The agent rebuilds from AGENTS.md + wiki + the issue.
- Branch `task/<issue#>-<slug>`, one issue at a time in order; if blocked,
  comment the exact error on the issue and move to the next unblocked task.
  Never silently skip, never start a second issue.
- TDD red-green inside each PR: failing test first (quoted RED), then
  implement (quoted GREEN). Write the test, run it, quote RED, commit
  `test(<scope>): … (#<issue#>)`, then implement. Load the clean-code-tdd
  skill before coding.
- Core logic: JVM tests via `./test.sh` (plain `javac`/`java`, no JUnit, no
  external dependencies). `./test.sh` also measures JaCoCo coverage into
  `out/coverage/`, prints a summary with a mermaid bar chart and per-package
  table, and fails when line coverage is below 85% or branch coverage is
  below 70% (  `scripts/coverage_gate.py`; thresholds ratchet up as coverage
  improves). CI publishes the summary and uploads the `coverage-report`
  artifact. Main pushes append a row to `history.csv` on the orphan
  `coverage-history` branch; the summary shows a mermaid line trend of the
  last 30 points and PRs show delta vs latest main (#192). Android/UI behavior:
  adb smoke verify (install,
  launch, dumpsys, curl), quoted the same way. Docs/tooling tasks with no
  testable behavior say so in the PR and get the `no-test-required` label.
- main protected: PR-only, no direct pushes, no force-push, squash merge;
  strict required checks: conventional-commits, build, test, format,
  architecture, test-presence, wiki (branch up to date with main). Push the
  branch, open the PR, stop; Muse reviews and merges.
- Commits: `<type>(<scope>): <summary> (#<issue#>)` with type in
  feat|fix|docs|style|refactor|perf|test|build|ci|chore|revert. PR title omits
  the issue number (GitHub appends the PR number on squash merge); body has
  `Closes #<issue#>` plus verify output.
- Issue native status automated (.github/workflows/issue-state.yml): pushing
  `task/<n>-<slug>` labels the issue In progress (+label), opening its PR
  sets In review, parents (milestone/epic) propagate to In progress, merging
  closes it, and a parent auto-closes when all sub-issues close. Do not
  hand-edit status labels.
- Quality gates in CI: `./format.sh --check`, core/ Android-freedom, and
  app/src changes require test/ changes (label `no-test-required` exempts
  docs/tooling PRs). Run `./format.sh` before committing Java.
- Every PR updates touched wiki page(s) + adds one log entry file
  `docs/wiki/log/<date>-<pr>.md` (never append to a shared log file; run
  `python3 scripts/wiki_log_index.py` to refresh the gitignored index).
  Every choice is recorded as a numbered record in docs/decisions/ (catalog:
  DECISIONS.md) in the same PR. Never commit secrets or tokens; tokens are
  generated on-device at runtime.
