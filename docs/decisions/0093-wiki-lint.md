---
title: Wiki lint pass at epic boundaries (#173)
description: "Adopt a fail-closed scripts/wiki_lint.py CI gate plus the llm-wiki epic-boundary lint checklist covering wiki links/index/state, decisions shelf frontmatter/index/decision references, log shelf validation, and ICM audit reporting."
status: accepted
date: 2026-12-18
tags: [docs, wiki, icm, ci, lint]
type: decision
---

# Wiki lint pass at epic boundaries (#173)

`scripts/wiki_lint.py` is the mechanical wiki lint gate, wired into the CI
`wiki` job before the generated log-index check. It fails closed on missing
or empty `docs/wiki` required files (`index.md`, `state.md`, `log.md`,
`log/CONTEXT.md`), fewer than two top-level pages, unlinked/orphan top-level
pages, missing H1 headings, broken relative links, decision references that
resolve to no record, missing or empty state checkpoint sections, invalid
`Updated:` dates, state `Done` entries still marked "in review", missing
`docs/decisions` files, wrong decision filenames, missing/malformed
frontmatter fields, invalid status/date/type, missing H1 bodies, unindexed
decision records and stale links in `docs/decisions/_index.md`.

The `llm-wiki` skill now carries the epic-boundary lint checklist:
contradictions across pages/code/decisions, stale claims superseded by newer
decisions (for example bore.pub), orphan pages or concepts without pages,
missing cross-references, decisions shelf health and ICM structural audit
(entry-file routing, generated indexes, folder contracts, one home per fact,
duplicate numbering). The lint report and fixes ride in the PR's own
`docs/wiki/log/<date>-<pr>.md` entry; structural ICM findings are filed as
GitHub issues instead of silently rewriting history.

The first full run (#173) refreshed `state.md` to the Epic 1-5-complete /
Epic 6-started checkpoint, removed stale "WSS wiring follows" and
"Cache/subscriber rotation remains staged" claims from architecture, updated
supervised-mode/tunnels provider claims (Go agent implements `supervise`; #61
repurposed after bore.pub died; `ssh-proxy` direct TCP candidates), clarified
that the HealthProbe SPI is staged while production uses `HttpTunnelHealthProbe`,
and confirmed `docs/TASKS.md` is only the decision-0039 pointer to the
archived task list while closed issues are the tracker.

Alternatives: keeping the inline CI Python snippet (rejected: only checked
index links and relative links, with no decisions/state/log shelf checks);
failing on legacy duplicate decision numbers immediately (rejected temporarily:
existing collisions need a separate renumber and reference migration, filed
as an ICM audit issue); rewriting historical log entries to remove stale
claims (rejected: log shelf is append-only PR history).

Update (#252): `scripts/wiki_lint.py` now rejects duplicate decision record
numbers fail-closed. Legacy collisions were renumbered to `0098`-`0118` with
history notes; see [0119](0119-duplicate-decision-numbers.md). Historical wiki
log entries stay append-only.
