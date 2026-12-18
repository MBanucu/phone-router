---
title: Add/edit route UI with five preset templates (#100)
description: "MainActivity hosts a DAO-backed route editor with shared-rule form validation, five non-seeded preset templates, add/edit/delete with delete confirmation, and changes that the next 1 s service tick publishes to the service list."
status: accepted
date: 2026-12-18
tags: [ui, android, admin, routing]
type: decision
---

# Add/edit route UI with five preset templates (#100)

Android-free core behavior lives in `core.ui`:

- `RouteForm` carries the 14 editable route fields as wire strings plus
  `RouteForm.fromRoute` for edit prefill and `RouteForm.blank()`.
- `RouteFormValidator` mirrors the server `Route` model and admin API
  boundary rules through the shared `RegistryValidation` helpers and enum
  `fromWire` parsers. It collects every field error instead of failing open:
  required text must be non-blank, `publicPath` is one `/<segment>` not
  starting with `_` and free of query/fragment/backslash/control/space
  characters, `upstream` is `http(s)://host[:port]`, `tcp://host:port` or
  `host:port` with safe host/port and no whitespace/CR/LF, enum values must
  match wire values, and notes may be blank but not null. `RouteValidation`
  holds exactly one of a valid `Route` or a non-empty error list.
- `RouteTemplates.all()` holds the five design templates (herdr via ttyd,
  SSH to NixOS via bore, SSH to Termux via Pinggy, website via Cloudflare
  Quick, phone-app HTTP via directory JSON). Each is a valid form preset and
  fills the form only; templates are never written to `routes`, so a fresh
  install has no default routes (`RegistrySchema` remains DDL-only).
- `RouteEditorViewModel` persists through `SqliteRouteDao`: save validates
  the form, rejects duplicate names, duplicate `publicPath` owners and
  renamed edits (mirroring the admin API 409/400 rules), creates or updates
  one row, and reloads the sorted route list. Edit/delete of a missing route
  fails closed with an error list and leaves storage unchanged.

Android wiring:

- `RouteEditorPanel` builds the route list, preset buttons, form inputs and
  Spinners. Preset clicks call `applyTemplate` only. Edit loads the stored
  route and locks the name field; save calls `viewModel.save` and renders
  validation/storage errors; delete always goes through an `AlertDialog`
  confirmation before `viewModel.delete`.
- `MainActivity` owns a `RegistryDatabase` and `RouteEditorViewModel`
  (`registryDatabase.routes()`), adds the panel inside the scrollable screen,
  refreshes the route list on resume, and closes its database on destroy.
  Route changes are committed through the DAO; the existing 1 s
  `RouterService` tick keeps reading `ServiceCatalog` and `RouterHandler`
  from the same database, so route list and shortcut/tunnel behavior pick
  the change up on the next tick. No token or network admin call is needed.

Tests: `RouteFormValidatorTest` covers valid/invalid fields, enum errors and
fail-closed null input; `RouteTemplatesTest` covers five distinct valid
presets; `RouteEditorViewModelTest` and `RouteEditorWiringTest` run against
real SQLite for fresh-not-seeded, preset-fills-only, save/edit/delete,
conflicts and next-snapshot visibility; `RouteUiWiringTest` checks the
MainActivity/panel wiring and confirm dialog.

Alternatives: duplicating client-side validation rules instead of sharing
`RegistryValidation` (rejected: drift from server); seeding the five
templates as default routes (rejected: empty-registry honesty and issue
rule "never seeded"); editing through the authenticated HTTP admin API from
the UI (rejected: would require storing/provisioning a directory token in the
Activity; DAO is local and token-free); exposing all enum fields as free text
(rejected: spinners prevent invalid wire values while the validator still
rejects them fail-closed at the boundary).
