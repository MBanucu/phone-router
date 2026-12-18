# AGENTS.md — rules for every agent working in this repo

Read this first, every session. Detail: docs/BRIEF.md (architecture),
docs/DECISIONS.md (adopted decisions), docs/TASKS.md (epic/milestone/task
split), docs/CLEAN_CODE.md (clean code rules).

## Workflow
- Load the `clean-code-tdd` skill
  (.agents/skills/clean-code-tdd/SKILL.md) and the `llm-wiki` skill
  (.agents/skills/llm-wiki/SKILL.md) before
  implementing any issue; it is the step-by-step procedure.
- One GitHub issue at a time, in order. Issue state is automated
  (.github/workflows/issue-state.yml): pushing `task/<n>-<slug>` labels the
  issue native status **In progress** (+label), opening its PR sets
  **In review**, parents (milestone/epic) propagate to In progress,
  merging closes it, and a milestone/epic auto-closes when all its
  sub-issues are closed. Do not hand-edit status labels.
- `main` is protected: **PRs only**, no direct pushes, no force-push.
  Branch `task/<issue#>-<slug>`, push branch, open PR, stop; Muse reviews
  and merges. Required checks: conventional-commits, build, test, format,
  architecture, test-presence, wiki (strict:
  branch must be up to date with main).
- **Conventional Commits only**, CI-enforced on PR title and every commit:
  `<type>(<scope>): <summary> (#<issue#>)`, type in feat|fix|docs|style|
  refactor|perf|test|build|ci|chore|revert. PR title omits the issue number
  (GitHub appends the PR number on squash merge); PR body has `Closes #<n>`
  plus verify output.
- If blocked: comment the exact error on the issue, move to the next
  unblocked task. Never silently skip, never start a second issue.

## Test-driven development
- Red → green inside each PR: write the failing test first, run it, quote
  the RED output, commit `test(<scope>): … (#<issue#>)`, then implement
  until green. PR body quotes both runs.
- Core logic: JVM tests via `./test.sh` (plain javac/java, no JUnit, no
  external dependencies). Android/UI behavior: adb smoke verify (install,
  launch, dumpsys, curl) quoted the same way.
- Docs/tooling tasks with no testable behavior say so in the PR.

## Clean code (Robert C. Martin, *Clean Code*)
Full rules in docs/CLEAN_CODE.md. The short version:
- Intention-revealing names; classes are nouns, methods are verbs; one word
  per concept (`endpoint`, not mixed synonyms).
- Small functions that do one thing at one abstraction level; ≤3 arguments;
  no flag arguments. Classes have one responsibility; core logic stays
  Android-free under `core/`, Android classes only adapt.
- No duplication — extract on the third copy.
- Comments explain *why*, never *what*; no commented-out code.
- Exceptions over error codes; no `null` where empty/Optional/result type
  works; validate at boundaries, fail fast with a clear message; never
  swallow exceptions silently.
- Tests are code: one concept per test, behavior-naming test methods.
- Boy Scout rule: leave touched files cleaner; no drive-by rewrites.
- Run `./format.sh` before committing Java; CI checks formatting,
  core/ Android-freedom, and that app/src changes come with test/ changes
  (label `no-test-required` exempts docs/tooling PRs).

## Wiki (LLM-maintained context)
- Load the `llm-wiki` skill (.agents/skills/llm-wiki/SKILL.md); read `docs/wiki/index.md` first, then only the pages you need;
  `docs/wiki/state.md` is the current checkpoint.
- Every PR updates the wiki page(s) it touches and appends one line to
  `docs/wiki/log.md`. Decisions still go to `docs/DECISIONS.md`.
- Workspace structure follows ICM (folder structure as agent architecture);
  load the `icm-architect` skill (.agents/skills/icm-architect/SKILL.md)
  before restructuring folders/docs or auditing context layout.

## Stack (decided, see docs/DECISIONS.md)
- App: plain Java 17, **zero external dependencies**, no Gradle, no Kotlin.
  Build via vendored termux-apkbuild: `./build.sh`; install/launch:
  `./install.sh` (adb to the phone at 127.0.0.1:5555).
- HTTP/WebSocket/SSE server is written in-repo (`core/http` etc.).
- Gadget agent (Epic 5): Go, single binary, `coder/websocket` the one
  allowed dependency.
- Record every choice you make in docs/DECISIONS.md in the same PR.
- Never commit secrets/tokens; tokens are generated on-device at runtime.
- Never move the ngrok dev domain or start ngrok without Michael's
  explicit go-ahead (Epic 7).
