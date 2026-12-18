# _tools — copied ICM tools (standard library Python)

One job: hold the reusable ICM workspace scripts (`index.py`, `links.py`)
copied unchanged from the icm-architect skill.

## Inputs
- Reference (every run): `../.agents/skills/icm-architect/SKILL.md`,
  `../docs/decisions/CONTEXT.md`, `../docs/wiki/log/CONTEXT.md`.
- Notes/records: markdown files with optional YAML frontmatter
  (`title`, `description`, `status`, `tags`, `type`) and subfolders with a
  `CONTEXT.md` record (used for `docs/decisions/`).
- Workspace tree: every `.md` outside dot-folders and skipped dirs
  (`node_modules`, `_archive`, `_templates`, `raw`).

## Process
- `index.py FOLDER [FOLDER ...]`: build `_index.md` from notes and subfolder
  `CONTEXT.md` records; generated files are never hand-edited.
  Run `python3 -I _tools/index.py docs/decisions`; that index is tracked.
- `links.py [ROOT] [--skip FOLDER ...] [--graph FILE]`: report broken
  markdown links, `consumes:`/`produces:` paths, `@import` pointers and
  backticked paths under `## Inputs`; `--graph` optionally writes JSONL;
  standard library only, no other writes.
- Do not edit these copies for project logic; project-specific checks live in
  `../scripts/`. Wiki log index generation is separate
  (`../scripts/wiki_log_index.py`) and gitignored by decision 0044.

## Outputs
- `docs/decisions/_index.md` (tracked, generated) and optional graph file;
  console report and exit status 0/1.

## Check
Run from repo root: `python3 -I _tools/index.py docs/decisions` then
`python3 -I _tools/links.py` (must exit 0 with 0 broken); decisions contract
also runs `python3 scripts/wiki_lint.py`, and CI's wiki job enforces lint.
