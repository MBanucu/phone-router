# Wiki log shelf — contract

## Inputs
- Entry files `docs/wiki/log/<date>-<pr>.md`: one file for each merged PR.
- `scripts/wiki_log_index.py`: builds the index from the entry files.

## Process
- Every PR adds its own new entry file named `<YYYY-MM-DD>-<pr>.md` where
  `<pr>` is the PR number (for example `2026-12-18-157.md`).
- An entry file holds one line starting with `- <YYYY-MM-DD> ` that says
  what changed. Never append to a shared file, so parallel branches do not
  conflict on the log.
- Pre-PR history entries use `<YYYY-MM-DD>-<NNN>-<slug>.md` to keep their
  original order.
- Do not commit `_index.md`: each branch regenerates it on demand so it
  cannot conflict on merge.

## Outputs
- `docs/wiki/log/_index.md` (generated, gitignored), rebuilt on demand:
  `python3 scripts/wiki_log_index.py`.
- The catalog pointer is [docs/wiki/log.md](../log.md).

## Check
- `python3 scripts/wiki_log_index.py --check` validates names, real calendar
  dates and entry lines, and rejects a missing or stale local `_index.md`.
- The CI `wiki` job runs `python3 scripts/wiki_lint.py` (links, index,
  state and decisions shelf) then generates `_index.md` and runs that check.
