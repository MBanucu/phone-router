---
title: "Graph design images and accessibility (#391)"
description: "Android-free screen-reader descriptions and accessible target entries for the graph diagram and its detail pages, rendered by the Android graph views, plus phone design images."
status: accepted
date: 2026-12-20
tags: [graph, ui, accessibility, design, epic-12]
type: decision
---

# Graph design images and accessibility (#391)

History: originally recorded as decision 0176; renumbered to 0177 after
[decision 0176](0176-app-block-diagram-canvas.md) (#387) merged, then to
0178 after [decision 0177](0177-ssh-directory-name-trust-model.md) (#395)
merged.

Epic 12 (#385) adds an interactive directory-network block diagram in the
app. Issue #391 adds design images and screen-reader accessibility after the
graph screen (#388), detail pages (#389) and live updates (#390).

## Decision

- `core.ui.GraphAccessibility` builds screen-reader text without Android.
  `diagramDescription(NetworkGraph)` returns
  `Network diagram: N blocks, M connections.` plus joined `Blocks:` and
  `Connections:` sentences; a block sentence is
  `<Kind> <label>, state <state>` with optional health and generation, and a
  connection sentence is
  `<Type> <label> from <from> to <to>, protocol <protocol>, <direction>, state <state>`
  with optional health and generation. `entries(NetworkGraph)` returns
  blocks first and then connections as `GraphAccessibleEntry` records
  (target id, target type, type label, title, subtitle and description),
  reusing the same kind, subtitle and relation labels as detail pages.
  `detailDescription(GraphDetailPage)` and `linkDescription(GraphDetailLink)`
  read the target type, title and subtitle as `Detail for ...` and
  `Open ...`. Null inputs fail closed.
- `GraphDetailViewModel` helper methods (`nodeLabel`, `nodeSubtitle`,
  `nodeKindLabel`, `connectionRelation`, `connectionTypeLabel`) become
  package-private static so the accessibility entries and the detail pages
  use one set of labels.
- `GraphDiagramView` sets its content description to the full diagram
  description (including the empty graph counts), raises tap slop to 24 dp
  and sizes block title, subtitle and arrow label text from `scaledDensity`
  (13, 10 and 10.5 sp).
- `GraphPanel` adds a `Blocks and connections` section below the diagram with
  one clickable, focusable row per block and connection, minimum 48 dp height,
  row content description from the entry description and row click opening
  the detail page; the section hides when the graph is empty or stopped. The
  legend now spells out the colour meaning in sentences: green live or
  connected, amber idle, red disconnected or expired, muted unknown.
- `GraphDetailPanel` sets its content description from the detail
  description, labels the back link `Back to network diagram`, marks the
  decorative state dot `IMPORTANT_FOR_ACCESSIBILITY_NO`, groups each info row
  as `<label>: <value>` with the child text views hidden from accessibility,
  and labels tappable link rows with `linkDescription`.
- Design images are live phone screenshots in `docs/design/`:
  `ui-graph.png` (diagram top), `ui-graph-bottom.png` (scrolled accessible
  target list), `ui-graph-detail.png` (block detail page) and
  `ui-graph-connection-detail.png` (connection detail page).

## Rationale

Keeping the text builder Android-free lets JVM tests check wording, counts,
optional health and generation, entry order and fail-closed validation, while
the views stay thin adapters. A visible list gives screen-reader and keyboard
users the same targets as the canvas, which has no per-block Android views.
Grouped info rows stop TalkBack from reading a label and its value as
separate items, and scaled font sizes and a wider tap slop make the canvas
easier to use.

## Alternatives

Describing only the whole canvas was rejected because it gives screen-reader
users no way to open a target. Virtual accessibility nodes on the canvas were
rejected as more complex than a list that shares the detail navigation.
Reading raw attribute keys was rejected in favour of the humanised labels the
detail pages already use. Hand-written SVG mockups were replaced by live
phone screenshots so the design images show the real app.

## Consequences

- Screen readers get a full diagram description and one focusable entry per
  block and connection that opens the same detail page as a canvas tap.
- Detail pages, info rows, links and the back link have readable labels and
  hide decorative glyphs from accessibility.
- Regenerating the design images needs the app running on the phone with a
  started directory and configured routes and gadgets.
