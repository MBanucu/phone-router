---
name: llm-wiki
description: Maintain and use the project LLM-wiki in docs/wiki. Load before implementing any issue (read context) and before opening any PR (update wiki). Covers ingest, query, update, and lint procedures.
---

# LLM-wiki

The wiki in `docs/wiki/` is compiled project knowledge: read it instead of
re-deriving context, and keep it true as you work. Raw sources stay in
`docs/BRIEF.md`, `docs/DECISIONS.md`, and GitHub issues.

## Query (start of every task)
1. Read `docs/wiki/index.md`, then `docs/wiki/state.md`.
2. Read only the topic pages your issue touches.
3. If wiki and code/issues disagree, trust code/issues and fix the wiki
   in your PR; note the contradiction in the PR body.

## Update (before opening every PR)
1. Update the topic page(s) your change touches: behavior, rationale,
   current state. Do not restate code.
2. Add one new file `docs/wiki/log/<date>-<pr>.md` (one line starting
   `- <date>`, date, issue/PR, what changed) and run
   `python3 scripts/wiki_log_index.py` to refresh the gitignored index.
   Never append to a shared log file (parallel branches would conflict).
3. At a milestone boundary, rewrite `docs/wiki/state.md`
   (done / in-flight / next / blockers).
4. New decision? Record it in `docs/DECISIONS.md`; summarize + link in wiki.
5. New page? Link it from `index.md` (CI wiki-lint enforces).

## Ingest (new external knowledge)
1. Summarize into the relevant topic page with source + date.
2. Flag anything that contradicts existing pages instead of overwriting
   silently; resolve or record as open in state.md blockers.

## Lint (when asked, or at milestone boundaries)
- Broken links / unindexed pages: CI wiki job checks mechanically.
- Stale claims: compare state.md against open issues and merged PRs.
- Orphan or duplicated content: merge pages, keep index accurate.
- Report findings as issues; do not silently rewrite history in
  `docs/wiki/log/` entries.
