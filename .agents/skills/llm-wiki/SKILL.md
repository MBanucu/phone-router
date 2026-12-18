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
5. New page? Link it from `index.md` (CI `scripts/wiki_lint.py` enforces).
6. Run `python3 scripts/wiki_lint.py` and `python3 scripts/wiki_log_index.py`
   before opening the PR.

## Ingest (new external knowledge)
1. Summarize into the relevant topic page with source + date.
2. Flag anything that contradicts existing pages instead of overwriting
   silently; resolve or record as open in state.md blockers.

## Lint (epic boundaries and when asked)
Run from the repo root:
`python3 scripts/wiki_lint.py` and `python3 scripts/wiki_log_index.py --check`.
Both fail closed on missing/empty input, broken links, malformed dates and
stale indexes. Then walk the manual checklist:
1. **Contradictions:** compare current pages against the code, open/closed
   issues and newer decisions; fix pages that disagree (trust code/issues).
2. **Stale claims:** compare `state.md` Done/In flight/Next against closed
   issues and merged PRs; remove "in review", "staged", "wired later" or dead
   provider claims superseded by newer decisions/evidence (e.g. bore.pub).
   Do not rewrite historical log entries; supersede a decision with a new
   numbered record linked from the old one.
3. **Orphans and concepts without pages:** every wiki page must be linked
   from `index.md`, every decision record from `docs/decisions/_index.md`;
   create/merge a page for a concept only reachable in passing, or remove
   the dangling mention.
4. **Missing cross-refs:** wiki decision numbers (`decision NNNN`) must
   resolve to a record and topic pages should link related pages/sources;
   `scripts/wiki_lint.py` checks link targets and decision references.
5. **Decisions shelf health:** frontmatter required fields, status
   accepted/open, real calendar dates, `type: decision`, one home per fact,
   no duplicate numbers, generated `_index.md` refreshed with
   `python3 -I _tools/index.py docs/decisions`.
6. **ICM audit:** `AGENTS.md` stays a small routing catalog; generated
   indexes are rebuilt, not hand-edited; working folders state their contract
   in `CONTEXT.md`; one home per fact. Report structural findings (duplicate
   decision numbers, missing folder contracts, ambiguous ownership) as
   GitHub issues rather than silently rewriting history.
7. **Report:** file the lint report and fixes in the PR's own
   `docs/wiki/log/<date>-<pr>.md` entry (one file per PR; never append to a
   shared log).
