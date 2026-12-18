---
title: Wiki log as shelf
description: "docs/wiki/log.md is a catalog pointer; each merged PR adds docs/wiki/log/<date>-<pr>.md; index is generated and not committed."
status: accepted
date: 2026-12-18
tags: [docs, icm, wiki]
type: decision
---

# Wiki log as shelf — ICM (#153)

`docs/wiki/log.md` is a catalog pointer; each merged PR adds its own entry file `docs/wiki/log/<date>-<pr>.md` with one line starting `- <date>`. The generated index (`docs/wiki/log/_index.md`) is rebuilt by `scripts/wiki_log_index.py` and is not committed, so parallel branches add entries without conflicting. The `wiki` CI job validates entries through that script (`--check`) alongside the link gate. Existing log entries were migrated verbatim into the shelf; pre-PR history keeps numeric order prefixes (`000-seed` …). The choice breaks the usual committed-index rule on purpose: it keeps the log merge-conflict-free (contract in `docs/wiki/log/CONTEXT.md`).
