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
  external dependencies). `test.sh` runs selected `*Test.java` mains in one JVM
  through `TestRunner` after an isolation audit and incremental content-hash
  compile cache under `out/test-cache/`; local default skips coverage, while
  `--fast` is explicit, `--only <pattern>` and `--affected` select partial
  classes/packages/globs or git-diff-mapped tests fail-closed (no match or
  unmapped code exits non-zero), and `--parallel [N]` / `--jobs N` runs N
  single-JVM shards. Partial modes refuse `--coverage`. Coverage is opt-in
  locally with `./test.sh --coverage` and the CI default (`CI=true` or explicit
  `./test.sh --coverage` in the workflow/verify script): pinned JaCoCo writes
  into `out/coverage/`, prints a summary with a mermaid bar chart and
  per-package table, and fails when line coverage is below 85% or branch
  coverage is below 70% (`scripts/coverage_gate.py`; thresholds ratchet up as
  coverage improves). Parallel coverage shards merge exec files through the
  pinned JaCoCo CLI and fail closed on missing shard data. The gate fails
  closed on empty/header-only CSV, missing required columns, negative counts
  or zero totals; `ci_wiring_check.py` enforces `./test.sh --coverage` in CI
  and `verify-coverage.sh`. CI publishes the summary and uploads the
  `coverage-report` artifact. Main pushes append a row to `history.csv` on the
  orphan `coverage-history` branch; append validates the new report and
  existing history before an atomic replace, dedupes by commit, and the
  summary shows an all-points mermaid line trend with unique date+commit
  x-axis labels, a labeled history table (`Date | Commit | Line percent |
  Branch percent`) and delta vs the latest prior main row for PRs and main
  pushes (#192/#313, decision 0144); package table headers stay explicit. Use
  the `fast-tests` skill for focused iteration; run
  the full suite before a PR. Android/UI behavior: adb smoke verify (install,
  launch, dumpsys, curl), quoted the same way. Docs/tooling tasks with no
  testable behavior say so in the PR and get the `no-test-required` label.
- main protected: PR-only, no direct pushes, no force-push, squash merge;
  strict required checks (branch up to date with main): conventional-commits,
  build, test, format, architecture, test-presence, wiki, gates, agent,
  verify-classes and the four verify shards `verify (local)`,
  `verify (coverage)`, `verify (coverage-trend)`, `verify (rotation)`
  (decision 0142). Push the branch, open the PR, stop; Muse reviews and merges.
  Merge queue is **not available** on this personal-account public repository:
  the ruleset API rejects `merge_queue` with HTTP 422 `Invalid rule
  'merge_queue': ` and classic protection has no queue setting, so `strict`
  stays enabled; workflow `merge_group` triggers and skip/gate wiring are
  ready if the repository moves to an organization (decision 0142, issue
  #284).
- Commits: `<type>(<scope>): <summary> (#<issue#>)` with type in
  feat|fix|docs|style|refactor|perf|test|build|ci|chore|revert. PR title omits
  the issue number (GitHub appends the PR number on squash merge); body has
  `Closes #<issue#>` plus verify output.
- Issue native status automated (.github/workflows/issue-state.yml): pushing
  `task/<n>-<slug>` labels the issue In progress (+label), opening its PR
  sets In review, parents (milestone/epic) propagate to In progress, merging
  closes it, and a parent auto-closes when all sub-issues close. Do not
  hand-edit status labels.
- Quality gates in CI: `./format.sh --check` (unknown arguments exit 2 instead
  of rewriting), core/ Android-freedom via `scripts/architecture_check.py`
  (rejects `android.*` imports and fully-qualified references), and app/src
  changes require a substantive `*Test.java` change in the same package via
  `scripts/test_presence.py` (label `no-test-required` exempts docs/tooling
  PRs; an unrelated test or `*Verify.java` fixture does not satisfy it). Run
  `./format.sh` before committing Java. Workflow actions are pinned to
  audited Node24 commit SHAs (decision 0143); tool jars (JaCoCo,
  google-java-format) and Go module/build caches are
  cached by pinned actions keyed by version+sha, enforced by
  `scripts/ci_wiring_check.py`, and `scripts/verify-ci-gates.sh` self-tests the
  gates with bad inputs (decision 0126).
- Docs-only PRs (`docs/**` only) skip heavy CI work via a SHA-pinned
  `dorny/paths-filter` `changes` job with `predicate-quantifier:
  some-with-excludes` and a `'**'`/`'!docs/**'` code filter; the decision
  step emits `code=false` only for `pull_request` events, while `push`,
  `merge_group` (if a queue is ever available) and filter failure all keep
  `code=true` full CI fail-closed. Required `test`, `build`,
  `verify-classes` and `verify` jobs stay `always()` and run skip-with-success
  notice steps when `code == 'false'` (never pending); `verify` has the
  stable name `verify (${{ matrix.shard }})`. `test-presence` runs for
  `pull_request` and `merge_group` using the merge-group base/head SHAs;
  `conventional-commits` reports success with a notice on `merge_group` after
  the PR check validated title/commits (decision 0128, 0142).
  `scripts/ci_wiring_check.py` enforces the wiring and
  `scripts/verify-ci-gates.sh` self-tests bad fixtures.
- Deterministic verifiers run in CI `verify` matrix shards (`local`,
  `coverage`, `coverage-trend`, `rotation`) after the `verify-classes` job
  compiles core Java once and uploads `verify-classes`
  (`out/verify-classes`); each shard downloads the artifact into
  `out/verify-classes`, sets `PHONE_ROUTER_CORE_CLASSES`, and runs its grouped
  scripts fail-closed (empty shard, unexpected path, missing file or nonzero
  script exit fails). Verify scripts source `scripts/verify-java.sh`, which
  validates prebuilt core classes (must contain `RouterHandler.class`, no
  silent recompile) or compiles core locally when the env var is unset, and
  compiles only fixture sources; no verify script calls `javac` directly
  (decision 0125). Verify scripts and fixtures use bounded condition waits
  with named poll intervals, not fixed numeric sleeps; `verify-rotation`
  forces a 5-second lifetime and `verify-coverage-trend` uses a deterministic
  JaCoCo fixture while `verify-coverage` keeps the real `./test.sh` gate
  (decision 0129, enforced by `scripts/ci_wiring_check.py`). Live-network/external-binary scripts
  (`verify-cloudflared`, `verify-supervisor`, `verify-ssh-runners`,
  `verify-tailscale-serve`, `verify-zrok`, `verify-events-sse`) are excluded
  explicitly in the workflow comment; scripts that skip because a binary is
  absent exit 77, never 0. `scripts/ci_wiring_check.py` fails on unpinned
  actions, a deterministic script not assigned exactly once to a verify shard,
  an active excluded live script, missing compile/artifact/env wiring, direct
  `javac` in a verify script, or an unclassified `*Verify.java` class.
- Every PR updates touched wiki page(s) + adds one log entry file
  `docs/wiki/log/<date>-<pr>.md` (never append to a shared log file; run
  `python3 scripts/wiki_log_index.py` to refresh the gitignored index). CI
  generates the index before `--check`; missing or stale index, malformed
  names and invalid calendar dates fail. CI's `wiki` job also runs
  `python3 scripts/wiki_lint.py`: missing/empty/oversized or unlinked folder
  `CONTEXT.md` contracts, missing/empty wiki files, unlinked topic pages,
  broken relative links, bad state sections or Done claims still marked "in
  review", missing decision references, invalid or unindexed decision records
  and duplicate decision numbers fail closed. At epic
  boundaries run the `llm-wiki` lint checklist and file the report as the PR
  log entry; report ICM structural
  findings as issues. Every choice is recorded as a numbered record in
  docs/decisions/ (catalog: DECISIONS.md) in the same PR. Never commit
  secrets or tokens; tokens are generated on-device at runtime.
