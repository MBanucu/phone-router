---
title: App service list UI from RouterService snapshot (#99)
description: "MainActivity lists directory services from a RouterService-published snapshot with name, endpoint, generation, live expiry countdown, health and shortcutMode; core.ui.ServiceCatalog joins route and endpoint DAOs, ServiceListViewModel renders an empty state or deterministic text without displaying tokens, and the Activity only polls and shows text."
status: accepted
date: 2026-12-18
tags: [ui, android, admin, routing]
type: decision
---

# App service list UI from RouterService snapshot (#99)

History: originally recorded as decision `0091` (duplicate number shared with [AuthProvider SPI, built-in bearer/login providers, unavailable stubs and per-surface selection (#198)](0091-auth-provider-spi.md)); renumbered to `0117` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.ui.ServiceCatalog` reads `SqliteRouteDao.findAll()` and
`SqliteEndpointDao.findAll()` and joins them into one immutable,
name-sorted `ServiceListSnapshot`. The union is intentional: a route without
a current endpoint is a configured service awaiting registration, and an
endpoint without a route is a resolvable service, so both appear. Route
entries carry the route's `shortcutMode`; endpoint-only entries default to
`ShortcutMode.AUTO`, matching `ResolutionRoutes` when no route exists.

`core.ui.ServiceListViewModel` holds the latest snapshot Android-free and
renders a `ServiceListView` for a caller-supplied now value. Each entry shows
name, endpoint (`none` when absent), generation (`none` when absent),
countdown, health (`unknown` when absent) and `shortcutMode` wire value.
The countdown computes `expiresAt - now` in whole seconds rounded up so it
never shows zero before expiry, formats seconds/minutes/hours and prints
`expired` at or after expiry. An empty snapshot renders the single empty-state
text `No services yet`. The view model renders only those fields; gadget
identity, token hashes and bearer tokens are never included, and the UI reads
the local process database rather than an authenticated HTTP admin endpoint,
so it needs no token at all.

Production wiring stays in `RouterService`: the existing 1 s rotation thread
calls `ServiceCatalog.snapshot()` each tick and publishes the immutable
snapshot to a `volatile` static field (`RouterService.serviceListSnapshot()`).
A failed snapshot query logs and publishes `ServiceListSnapshot.empty()` so
the UI fails closed instead of showing stale data. Stopping or destroying the
service clears the catalog and publishes the empty snapshot. `MainActivity`
is a thin poller: while resumed it refreshes every second on the UI thread,
replaces the view model's snapshot from `RouterService.serviceListSnapshot()`,
and sets one `TextView` text. No database query or network call runs on the
UI thread.

Tests: `ServiceListViewModelTest` covers empty state, all displayed fields,
countdown boundaries (seconds, minutes, hours, one second remaining,
expired) and that gadget values/tokens never appear; `ServiceCatalogTest`
runs against real SQLite to cover the route/endpoint union, sorting, defaults
and live generation refresh; `ServiceListWiringTest` proves `RouterService`
publishes/clears the snapshot on its tick and `MainActivity` polls through
the view model without token references.

Alternatives: fetching `GET /_admin/routes` plus an admin endpoint from the
Activity (rejected: requires provisioning and storing a directory bearer token
inside the UI); adding RecyclerView or other UI dependencies (rejected: app
stack is plain Java with zero external dependencies); querying SQLite directly
in `MainActivity` (rejected: blocks the UI thread and bypasses
`RouterService` lifecycle/state); rendering only routes (rejected: hides
endpoint-only resolvable services).
