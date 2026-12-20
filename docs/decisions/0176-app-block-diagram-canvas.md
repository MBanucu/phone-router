---
title: "App block diagram canvas with service blocks (#387)"
description: "Add a seventh Graph destination whose Android Canvas view draws directory network graph blocks from the shared app state snapshot through an Android-free canvas model and deterministic layout; arrows, detail pages, event-driven updates and design polish remain follow-ups."
status: accepted
date: 2026-12-20
tags: [graph, ui, canvas, android, directory, epic-12]
type: decision
---

# App block diagram canvas with service blocks (#387)

History: originally recorded as decision 0173; renumbered to 0174 after
[decision 0173](0173-graph-arrow-rendering.md) (#388) merged, then to 0175
after [decision 0174](0174-graph-detail-pages.md) (#389) merged, then to
0176 after [decision 0175](0175-graph-live-updates.md) (#390) merged. Arrows
are implemented in decision 0173, detail pages in decision 0174 and live
updates in decision 0175.

Epic 12 (#385) adds an interactive block diagram of the directory network in
the app. Issue #386 (decision 0170) added the Android-free graph model and
the read-only `GET /_admin/graph` API. Issue #387 adds the app canvas that
draws the graph blocks. Connection arrows (#388), tap detail pages (#389),
event-driven live updates (#390) and design/accessibility work (#391) remain
separate follow-ups.

## Decision

- `AppScreen` gains a seventh destination `Graph` after `Status`; the bottom
  navigation bar renders its centered icon and label and `MainActivity`
  registers a `GraphPanel` for it and refreshes it from the shared
  `AppStateSnapshot` on observe, resume and the one-second refresh.
- `AppStateSnapshot` carries the current `NetworkGraph`. `RouterHandler`
  gains `networkGraph()` returning a fresh snapshot from the existing
  `DirectoryNetworkGraph` collector; `AppStateStore.updateGraph` publishes a
  changed graph without adding change events or badges; `RouterService`
  refreshes it on its one-second tick and clears it to `NetworkGraph.empty()`
  on stop, while the existing ngrok quota source stays wired into the graph.
- `core.ui` holds the Android-free canvas model. `GraphCanvasViewModel`
  groups graph nodes into sections by the fixed node kind order (device,
  gadget, service, route, lease, provider, process), builds a headline,
  block/service/connection counts and an empty-state text, and maps each
  node into a `GraphBlock` with kind label, detail text and a canvas tone of
  `ok`, `warning`, `critical` or `muted` from state and health. Service
  blocks summarize public path, origin, upstream or protocol where present.
- `GraphCanvasLayout` computes deterministic section-header and block
  positions in a grid of as many columns as fit a minimum block width, keeps
  blocks inside the viewport width, never overlaps boxes, reports the total
  height and returns a zero-height empty layout for an empty model. Invalid
  viewport widths, densities or models fail closed.
- Android `GraphCanvasView` is a custom `View` that measures its height from
  the layout and draws section headers and blocks as rounded rectangles with
  kind, label and detail text colored by tone, clipping long text. It draws
  no arrows in this issue. `GraphPanel` hosts the headline, summary, canvas
  and footnote in a `ScrollView` and shows the empty-state text when the
  graph is empty.

## Rationale

A dedicated `Graph` destination gives the diagram the full screen area and a
natural home for the arrow and detail-page follow-ups. Keeping the block
grouping, tone mapping and layout Android-free makes them testable in the
JVM suite without an emulator, while the Android view only adapts the layout
to `Canvas` primitives. Publishing the graph through the shared app state
snapshot reuses the existing UI refresh path and keeps the canvas honest to
the directory facts already exposed by the graph API.

## Consequences

- The bottom navigation shell now has seven destinations instead of six; the
  active destination, unread badge logic and saved screen selection work
  unchanged because they iterate `AppScreen.values()`.
- The canvas shows blocks only; connection arrows remain invisible until
  #388, blocks are not tappable until #389, and event-driven push updates
  remain #390 (the existing one-second snapshot refresh redraws the canvas).
- The graph snapshot is rebuilt on each one-second tick from the same
  `DirectoryNetworkGraph` source as `/_admin/graph`, so stale graphs clear on
  service stop and refresh failures.

## Verification

Red: `./test.sh --fast --only GraphCanvasViewModelTest` failed to compile
because the new `core.ui` canvas classes, `NetworkGraph.empty()`,
`AppStateSnapshot.graph()` and `AppStateStore.updateGraph` did not exist.
Green: focused canvas, wiring, state store, handler, graph model, navigation
and screen tests pass (`OK: 10 test class(es) passed`); full `./test.sh`
passes (`Runner: 209 test class(es) passed`); `./build.sh` builds
`out/phone-router.apk`; `./format.sh --check`, `architecture_check.py`,
`wiki_lint.py` and the decision index check pass. No adb/device smoke test
was run because no device is attached in this session; the Android canvas
drawing itself was not viewed on screen.

## Alternatives rejected

- Drawing the canvas from the HTTP API on the phone: unnecessary loopback
  round trip and token handling when the app already owns the live registry
  and graph collector.
- Computing layout inside the Android view only: harder to test and mixes
  geometry rules with drawing.
- Adding a graph tab without publishing the graph through shared state: would
  bypass the existing observe/resume/one-second refresh path used by all
  other screens.
