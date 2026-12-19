# docs — reference sources and knowledge shelves

One job: hold the project's stable reference sources and the compiled
knowledge shelves. Code lives outside this folder.

## Inputs
- Reference (every run): `../README.md`, `../AGENTS.md`.
- Sources: GitHub issues (epic > milestone > task), code under `../app/`,
  `../agent/`, `../scripts/`, and decisions in `decisions/`.
- Raw design material: `BRIEF.md` (architecture brief and protocols),
  `DECISIONS.md` (catalog pointer), `CLEAN_CODE.md` (review rules),
  `ssh-proxy.md` (SSH ProxyCommand guide), `registrar-api.md` and
  `registrar-api.openapi.json` (virtual registrar HTTP API contract),
  `on-demand-lease-protocol.md` and `on-demand-lease-protocol.schema.json`
  (on-demand lease `/_agent` message contract), `TASKS.md` (pointer only).

## Process
- `BRIEF.md`, `DECISIONS.md` and `CLEAN_CODE.md` are stable references; edit
  only when the design or rules change, and record a decision when a choice
  changes.
- `wiki/` compiles behavior, rationale and current state; follow
  [wiki/CONTEXT.md](wiki/CONTEXT.md) and [wiki/index.md](wiki/index.md).
- `use-cases/` holds per-step hand-written SVG use-case graphs and folder READMEs;
  follow [use-cases/CONTEXT.md](use-cases/CONTEXT.md) and check with
  `python3 scripts/use_case_svgs.py`.
- `decisions/` holds one numbered record per adopted decision; follow
  [decisions/CONTEXT.md](decisions/CONTEXT.md). `DECISIONS.md` stays only a
  pointer.
- `wiki/log/` holds one entry file per merged PR; follow
  [wiki/log/CONTEXT.md](wiki/log/CONTEXT.md).
- `_archive/TASKS.md` is historical (old task split archived by decision
  0039); never update it.
- Do not restate code or duplicate a fact already owned by wiki/decisions.

## Outputs
- Topic pages and log entries in `wiki/`, decision records in `decisions/`.
- Updated raw source docs only when the brief/rules themselves change.

## Check
Run from repo root: `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`, and
`python3 -I _tools/links.py`; CI's `wiki` job enforces lint and log index.
