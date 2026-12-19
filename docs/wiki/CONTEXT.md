# docs/wiki — compiled project knowledge

One job: keep compiled, agent-readable project knowledge current: behavior,
rationale and state, never a copy of the code.

## Inputs
- Reference (every run): `../BRIEF.md`, `../DECISIONS.md`,
  `../decisions/` (numbered records), `../CLEAN_CODE.md`.
- Working (every task): changed code under `../../app/`, `../../agent/`,
  `../../scripts/`, `../../test/`, and GitHub issues.
- Topic pages: [index.md](index.md), [state.md](state.md),
  [architecture.md](architecture.md), [graph.md](graph.md),
  [protocol.md](protocol.md), [tunnels.md](tunnels.md), [health.md](health.md),
  [shortcuts.md](shortcuts.md), [ssh.md](ssh.md),
  [trust-bundle.md](trust-bundle.md), [workflow.md](workflow.md).
- Log shelf: [log.md](log.md) and [log/CONTEXT.md](log/CONTEXT.md).

## Process
- Query: read `index.md`, then `state.md`, then only the topic pages the task
  touches; trust code/issues over stale prose and fix the wiki in the same PR.
- Update: change the touched topic pages (behavior/rationale/current state);
  add one new `log/<date>-<pr>.md` file (never append to a shared log);
  rewrite `state.md` at milestone boundaries; record new choices as numbered
  decisions.
- Lint: at epic boundaries and when asked, run the `llm-wiki` checklist
  (contradictions, stale claims, orphans, cross-refs, decisions shelf, ICM
  audit) and file the report in the PR's log entry; file structural findings
  as GitHub issues instead of silently rewriting history.
- Do not load every page at once or restate code; keep pages small enough for
  one context slice. Follow [workflow.md](workflow.md) for PR gates.

## Outputs
- Topic pages in this folder, `state.md`, and one log entry file under `log/`.
- `log/_index.md` is generated (gitignored) by `scripts/wiki_log_index.py`.

## Check
Run from repo root: `python3 scripts/wiki_lint.py` (required files, H1/index
links, broken links, state sections/date/Done drift, decision refs, folder
contracts) and `python3 scripts/wiki_log_index.py --check`; CI's `wiki` job
runs both. Run `python3 -I _tools/links.py` for the full link graph.
