---
title: "Graph block and connection detail pages (#389)"
description: "Android-free graph detail view model and navigation, plus an Android detail panel that renders service blocks and connection arrows with back and related-target taps."
status: accepted
date: 2026-12-20
tags: [graph, ui, detail, epic-12]
type: decision
---

# Graph block and connection detail pages (#389)

Epic 12 (#385) adds an interactive directory-network block diagram in the
app. Issue #389 adds the tap detail pages for blocks and connection arrows
after the graph screen and arrows (#423). Live updates (#390) and visual
design/accessibility (#391) stay separate follow-ups.

## Decision

- `core.ui.GraphDetailViewModel.detail(NetworkGraph, targetId)` resolves one
  tapped target id to an `Optional<GraphDetailPage>`; it fails closed with
  empty for unknown ids and rejects null or blank ids. Node ids and
  connection ids share the target space.
- A `GraphDetailPage` carries the target id and type (`node` or
  `connection`), a kind label (`Service`, `Connection · tunnel`), title,
  subtitle, state, health, ordered named sections and ordered tappable
  related links with a section title.
- Service and other block pages show `Status` fields (id, state, health and
  optional generation) plus a `Details` section built from the node
  attributes with humanised labels (`publicPath` becomes `Public path`) and
  every connection touching the block as tappable `Connections` links.
- Connection pages show `Connection` fields (id, from and to block labels,
  protocol, direction, state, health and optional generation), a `Details`
  section for attributes, a `Quota` section with source, humanised usage
  metrics as `used / limit` and optional quota error, and tappable `Blocks`
  links for the from and to blocks.
- `core.ui.GraphDetailNavigation` holds `DIAGRAM`/`DETAIL` state with one
  optional target id; `showDetail` strips and validates the id,
  `showDetail` with another target replaces the selection, and `back`
  returns to the diagram and clears the id.
- `GraphDetailPanel` is an Android `ScrollView` with a `Listener.onBack`
  callback. `open(NetworkGraph, targetId)` shows the page (or returns false
  and returns to the diagram for a stale id), `refresh(NetworkGraph)`
  re-renders an open page, `close()` returns to the diagram, and
  `isOpen()` reports state. The header shows the kind label, title,
  subtitle and a state pill colored by state and health; sections render
  labelled value rows; link rows are clickable and open the linked target
  in the same panel; the back link closes the panel and calls the listener.
- `GraphDiagram.targetAt(x, y, slop)` resolves a density-independent tap
  point: blocks win when the point is inside a block rectangle, otherwise
  the first arrow segment within `slop` wins; invalid points or slop fail
  closed. `GraphDiagramView` converts touch `ACTION_UP` coordinates (minus
  the horizontal centering offset) to diagram units and fires its
  `Listener.onTargetTap(targetId)` when a target is hit. `GraphPanel` wires
  the tap to `GraphDetailPanel.open`, swaps the diagram scroll for the
  detail panel, refreshes an open detail page from the live snapshot, and
  returns to the diagram on back, stale target, or empty/stopped graph.

## Rationale

Keeping target resolution, hit testing and page content Android-free lets
JVM tests cover service and connection detail contents, block-before-arrow
tap geometry, stale taps, quota fields and back navigation without the
Android runtime. The Android view and panel then stay thin adapters with
clickable related targets so users can move from a service to an arrow to
the peer block. Returning empty for a stale id makes a tap on a graph
snapshot that arrived between layout and touch fail closed instead of
crashing.

## Alternatives

Rendering detail pages by re-reading the database was rejected because the
graph snapshot already carries the complete node/connection facts and
quota reading. Showing raw attribute names was rejected in favor of stable
humanised labels. A modal dialog was rejected because long attribute,
quota and related-link lists need scrolling and back navigation.

## Consequences

- The graph screen opens detail pages on diagram taps through
  `GraphDetailPanel.open`, switches visibility between diagram and detail
  page, and returns to the diagram when the back link or stale target fires.
- Detail pages show the snapshot they were opened from and refresh from
  `GraphDetailPanel.refresh(NetworkGraph)` on each directory graph tick;
  event-driven graph updates remain #390.
- Visual design and accessibility polish for detail pages remains #391.
