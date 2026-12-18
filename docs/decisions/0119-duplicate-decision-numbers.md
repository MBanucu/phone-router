---
title: Unique decision record numbers and duplicate-number lint (#252)
description: "Each decision has one unique number: legacy collisions were renumbered above the high-water mark with history notes, references migrated, and scripts/wiki_lint.py rejects duplicate numbers fail-closed."
status: accepted
date: 2026-12-18
tags: [docs, wiki, icm, lint, ci]
type: decision
---

# Unique decision record numbers and duplicate-number lint (#252)

The wiki lint audit (#173) found legacy duplicate decision numbers:
`docs/decisions/` had 113 records for 93 unique numbers because parallel PRs
allocated the next number before earlier PRs merged. Each record now has one
unique number. The earliest-committed record keeps its original number; each
later duplicate was renumbered above the high-water mark (`0097`) and keeps a
`History:` note naming its original number and the record that still holds it.
The record that kept the old number also carries a history note pointing to
the renumbered record so old references remain traceable.

Renumbered records: `0046` manifest admission and lease -> `0098`;
`0047` bounded HTTP threads -> `0099`; `0047` register endpoint -> `0100`;
`0055` handover state machine -> `0101`; `0056` webhook HMAC -> `0102`;
`0062` handover wiring -> `0103`; `0064` process runner -> `0104`;
`0065` Pinggy runner -> `0105`; `0068` health probe SPI -> `0106`;
`0070` supervised mode -> `0107`; `0072` CandidateSource SPI -> `0108`;
`0078` tunnel runtime hardening -> `0109`; `0079` LAN forwarder -> `0110`;
`0081` fail-closed CI gates -> `0111`; `0083` agent skeleton -> `0112`;
`0084` agent resolve CLI -> `0113`; `0086` event transport SPI -> `0114`;
`0088` agent heartbeat/rotation -> `0115`; `0090` agent phone-unreachable ->
`0116`; `0091` service list UI -> `0117`; `0095` health probe wiring ->
`0118`.

All live wiki pages and decision cross-references were migrated; historical
wiki log entries were left append-only per the log shelf contract (their old
numbers still resolve to the kept record and the history notes bridge to the
renumbered record). `scripts/wiki_lint.py` now fails closed on duplicate
decision numbers, with a duplicate-number bad fixture in
`scripts/verify-ci-gates.sh`; `docs/decisions/_index.md` is regenerated.
Future work checks open PRs before allocating a number to avoid collisions.

Alternatives: adding a suffix to duplicate filenames (rejected: breaks the
`NNNN-slug.md` convention and `decision NNNN` references); deleting or editing
old records silently (rejected: history must stay traceable; history notes
record the old number); rewriting historical wiki log entries (rejected: the
log shelf is append-only PR history); leaving duplicate numbers ungated until
all old refs disappear (rejected: fail-closed lint prevents new collisions).
