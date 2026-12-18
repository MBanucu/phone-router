---
title: Decisions shelf
description: "DECISIONS.md is a catalog pointer; decisions live as numbered records in docs/decisions with a generated index."
status: accepted
date: 2026-12-18
tags: [docs, icm]
type: decision
---

# Decisions shelf (#154)

`docs/DECISIONS.md` is now a catalog pointer. Each adopted decision or build
choice lives in one numbered record `docs/decisions/NNNN-slug.md` with YAML
frontmatter (title, description, status, date, tags, type). The list of
records is generated into `docs/decisions/_index.md` by
`python3 -I _tools/index.py docs/decisions` and is never hand-edited.
Relative links are checked with `python3 -I _tools/links.py`.
