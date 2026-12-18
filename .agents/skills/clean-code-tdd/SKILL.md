---
name: clean-code-tdd
description: Implement one phone-router issue test-first with clean code (Robert C. Martin) - red/green TDD, naming, small functions, PR and conventional-commit workflow. Load before starting any implementation task in this repo.
---

# Clean code + TDD for phone-router

Load this skill before implementing any issue. AGENTS.md has the short
rules; docs/CLEAN_CODE.md and docs/TASKS.md have the detail. This skill is
the procedure.

## Procedure for one issue
1. Read the issue (`gh issue view <n>`), AGENTS.md, and the relevant
   docs/BRIEF.md section. Resync main, branch `task/<n>-<slug>`.
2. **Red:** write the smallest test that states the new behavior.
   - Core logic: JVM test under `test/` mirroring the core package, plain
     `main` + assertions, behavior-naming method
     (`flipRejectsStaleGeneration`). Run `./test.sh`; it must fail for the
     right reason. Quote the red output.
   - Android/UI: define the adb smoke verify (install, dumpsys, curl) and
     show it failing/absent before the change where practical.
   - Commit: `test(<scope>): <behavior> (#<n>)`.
3. **Green:** implement the minimum clean code that passes.
   - Names reveal intent; classes are nouns, methods verbs; one word per
     concept. No `data`/`info`/`util` dumping grounds.
   - Functions small, one thing, one abstraction level, ≤3 arguments, no
     flag arguments. Extract on the third duplication.
   - Core logic Android-free under `core/`; Android classes only adapt
     (intents, notifications, SQLite, UI).
   - Exceptions over error codes; no `null` where empty/Optional/result
     works; validate network/intent/config input at the boundary; fail
     fast with a message naming the expectation; never swallow silently.
   - Comments explain why, never what; delete commented-out code.
   - Boy Scout: leave touched files cleaner, call it out in the PR body.
4. **Verify:** `./test.sh`, `./build.sh`, and the adb smoke verify for
   Android-facing changes. Quote green output.
5. **PR:** commit `feat|fix|…(<scope>): <summary> (#<n>)`, push branch,
   PR title same without the issue number, body `Closes #<n>` + red and
   green output. Wait for checks (conventional-commits, build, test)
   green. Stop; Muse reviews and merges. Never push to main.

## Review checklist (apply to your own diff before opening the PR)
- [ ] Every name understandable without reading the implementation?
- [ ] Any function longer than ~20 lines or doing two things? Split.
- [ ] Any duplicated block appearing for the third time? Extract.
- [ ] Any comment restating code? Delete or turn into a why.
- [ ] Any null return/parameter, swallowed exception, magic number?
- [ ] Test names state behavior; one concept per test; red quoted?
- [ ] Decisions recorded in docs/DECISIONS.md; no secrets committed?
