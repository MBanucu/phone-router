---
title: Routes list, detail, grouped editor and live route rotation (#271)
description: "Routes renders clickable list tiles only, a detail page with ranked resolution candidates and health, and an editor grouped under Basics/Tunnel/Handover/Access; presets never seed routes; list/detail refresh live from the shared app state store; per-route rotation and list-routes extend the adb surface."
status: accepted
date: 2026-12-18
tags: [ui, routes, editor, adb, state]
type: decision
---

# Routes list, detail, grouped editor and live route rotation (#271)

Epic 8 (#268) replaces the overloaded single page with depth-first screens.
#271 turns the Routes destination into three pages driven by Android-free
state, keeping the existing route persistence rules and five form presets:

- `core.ui.RoutesNavigation` owns the list/detail/editor page state and back
  transitions (editor -> detail for an existing route, editor -> list for a
  new route, detail -> list).
- `core.ui.RoutesViewModel` renders from the shared `AppStateSnapshot`
  services snapshot plus configured routes from `RouteEditorViewModel`, so a
  stopped directory still shows configured routes with `no endpoint` and a
  running directory picks up live endpoint/generation updates without
  restart. `ServiceCatalog` now carries the full `Optional<Route>` on each
  `ServiceListEntry`.
- List tiles are clickable-only: health dot/tag, stable path, provider,
  generation and current endpoint. `local-only` routes show `LAN shortcut ·
  no public endpoint` and never leak a public endpoint in the list or detail.
  No edit/delete/rotate buttons live on list rows; only the header `+ Route`
  action creates a new form.
- Detail shows back, health, `/path · protocol · auth required|public`, an
  `Edit` button, Current endpoint / Generation / Provider (with owner) /
  Upstream / Endpoint expires (expiry + rotate countdown) / Health rows and
  ranked resolution candidates (fresh `CandidateMergeStrategy` results plus a
  derived tunnel candidate, filtered by shortcut mode: `never` hides local
  candidates, `local-only` keeps only local candidates). `Rotate endpoint now`
  and `Test resolve` show honest results from production rotation/resolution
  state rather than fabricated probe telemetry.
- `RouteEditorPanel` groups all editable fields into four cards — Basics
  (name, public path, upstream, protocol), Tunnel (provider, tunnel provider,
  resolution, tunnel owner), Handover (update mode, handover mode), Access
  (auth, local shortcuts, status, notes) — with wire values mapped to readable
  labels. Presets render only for a new route, fill the form only and never
  write to storage; delete is a bottom-of-editor `Delete route...` action
  behind an `AlertDialog` confirmation for existing routes.
- `RouterHandler.rotateService` / `RouterService.rotateRoute` rotate one
  route now (managed rotation or agent `rotate-now` order) and record a
  `rotate-route` audit entry via `AppStateStore.recordRouteRotation`, Routes
  badge/event and optional adb toast. `ShellControl` gains `list-routes`
  (sorted route config JSON) and `rotate --extra route:s:<name>` for shell
  parity; both require the running directory and fail closed otherwise.

Alternatives considered: keeping row edit/delete buttons on list tiles
(rejected by the approved design: rows are pure navigation); one flat 14-field
form (rejected: grouped cards keep client basics separate from tunnel,
handover and access tuning); synthesizing fake probe timestamps or loopback
candidates on detail (rejected: issue honesty rule; detail shows only stored
endpoint health/candidates and derived tunnel endpoint); keeping the old text
`ServiceListViewModel` (removed in favor of structured `RoutesViewModel` tiles
and detail); adding swipe-to-delete (rejected: delete stays explicitly
confirmed at the editor bottom).

Tests: `RoutesViewModelTest`, `RoutesNavigationTest`,
`RoutesScreenWiringTest`, `ServiceCatalogTest`, `RouteEditorViewModelTest`,
`RouteEditorWiringTest`, `RouteUiWiringTest`, `ServiceListWiringTest`,
`RouteRotationTest`, `ShellControlTest`, `AdbControlWiringTest`,
`AppStateStoreTest`, `AuditActionTest`. Supersedes the text service list
(decision 0117) and flat route editor layout (decision 0094) while preserving
their validation, preset-only and confirmed-delete rules.
