# Wiki log

The log is a shelf: one file per merged PR in [log/](log/CONTEXT.md),
named `<date>-<pr>.md` (for example `2026-12-18-157.md`). Each file holds
one line starting with `- <date>`.

- Rules and checks: [log/CONTEXT.md](log/CONTEXT.md)
- Regenerate the index: `python3 scripts/wiki_log_index.py` (writes
  `log/_index.md`, which is not committed so parallel branches do not
  conflict on the log).
- Check entries: `python3 scripts/wiki_log_index.py --check`.

Do not add entries to this file. Add a new file in `log/`.
