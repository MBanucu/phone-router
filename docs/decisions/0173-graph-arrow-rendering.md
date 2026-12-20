---
title: "Graph diagram connection arrows with protocol and state (#388)"
description: "Android-free diagram layout places graph blocks and connection arrows with protocol-state labels, directional arrowheads and state tones, rendered on a new Graph app screen fed by the live directory graph snapshot."
status: accepted
date: 2026-12-20
tags: [graph, ui, arrows, epic-12]
type: decision
---

# Graph diagram connection arrows with protocol and state (#388)

Epic 12 (#385) shows an interactive directory-network block diagram in the
app. Issue #386 defined the Android-free graph model and API (decision 0170).
Issue #388 adds the connection arrows with protocol and state on a Graph
destination. The separate app-canvas task (#387) was still open when #388
started, so this change also hosts the minimal block canvas needed to draw
arrows; detail pages (#389), event-driven updates (#390) and
design/accessibility work (#391) stay separate follow-ups.

## Decision

- `core.ui.GraphDiagramLayout` turns a `NetworkGraph` into deterministic
  geometry in density-independent units: blocks are grouped into vertical
  kind bands (`device`, `gadget`, `route`, `service`, `lease`, `provider`,
  `process`), up to two columns wide, with `GraphBlockPlacement` carrying the
  node id, kind, title, `kind · state` subtitle, state and tone.
- Each graph connection becomes one `GraphArrowPlacement` with its connection
  id, kind, endpoints, protocol, state, direction, tone, path points, label
  position and label text `<protocol> · <state>` (for example
  `https · active` or `wss · connected`).
- Arrows anchor on block edges and route orthogonally with a middle bend when
  endpoints do not align. `GraphDirection.FORWARD` draws one arrowhead at the
  target; `GraphDirection.BIDIRECTIONAL` draws arrowheads at both ends.
- `GraphStateTone.of` maps graph states to `LIVE` (active/connected), `IDLE`
  (idle), `FAILED` (disconnected/expired) and `UNKNOWN`. The Android
  `GraphDiagramView` uses green/amber/red/muted for arrow strokes, arrowheads,
  labels and block borders, and draws the protocol-state label in a rounded
  chip on the arrow path.
- The app gains a `Graph` bottom-navigation destination (`AppScreen.GRAPH`)
  hosting `GraphPanel`. `MainActivity` refreshes it each refresh tick from
  `RouterService.directoryGraph()`, which returns one snapshot from
  `RouterHandler.networkGraph()` and fails closed to empty when the directory
  is stopped or the snapshot throws. An empty snapshot shows the stopped hint
  and clears the diagram.
- Layout input validation fails closed on null graphs, non-finite coordinates,
  blank labels and arrows with fewer than two points; duplicate block or arrow
  ids are rejected by `GraphDiagram`.

## Rationale

The graph model already carries protocol, direction and state per arrow, so
the canvas derives labels and tones directly from that contract instead of
inventing values in the Android view. Keeping geometry and label text in
Android-free `core.ui` classes makes the arrow behavior testable in the JVM
and leaves the view as a thin adapter. A compact `protocol · state` label on
each arrow keeps every connection readable on a phone screen without opening
detail pages that are scoped to #389.

## Alternatives rejected

- Drawing arrows only inside the Android view: geometry, labels and tone
  mapping would need an emulator or source-text tests and could not be reused.
- Showing protocol and state in a separate legend only: the request asks for
  arrows with protocol and state, so each arrow names both directly.
- Wiring the view to the HTTP `/_admin/graph` endpoint: the in-process
  directory handler already owns the collector and avoids token handling in
  the UI.

## Verification

Red: `./test.sh --fast --only GraphDiagramLayoutTest` failed to compile
because the new `core.ui` diagram classes did not exist; `AppScreenTest`
required `AppScreen.GRAPH` and `GraphScreenWiringTest` required the new app
wiring. Green: the focused tests and `RouterHandlerTest` pass, the full
`./test.sh --fast` suite passes (210 test classes), `./build.sh` builds the
APK, and `./format.sh --check`, `scripts/architecture_check.py`,
`scripts/test_presence.py`, wiki lint and decision index checks pass.
