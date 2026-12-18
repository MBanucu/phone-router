---
title: Providers list/detail with per-provider quota and filterable actor-tagged Audit screen (#273)
description: "Providers renders clickable pool tiles only with per-provider health, lifetime and quota/usage plus a detail page (overview, quota, serving routes, observed health history, configuration, copy/routes/audit actions); Audit filters by category, tags every entry with its actor, pages newest-first and exports redacted entries; both refresh live from shared state and adb status reports provider health/quota."
status: accepted
date: 2026-12-18
tags: [ui, providers, audit, quotas, adb, state]
type: decision
---

# Providers list/detail with per-provider quota and filterable actor-tagged Audit screen (#273)

History: originally numbered 0135; renumbered to 0136 after #299
claimed 0135 on main.

Epic 8 (#268) splits the overloaded page into focused destinations. #273
replaces the flat provider quota TextView and the old paged audit log with
list/detail Providers and a category-filtered Audit screen over the shared
`AppStateSnapshot` (#269/#127), keeping adb parity and honest data.

- `core.ui.ProvidersViewModel` renders clickable provider tiles only:
  `ProviderListView`/`ProviderListTile` show role (control-plane ngrok or
  tunnel-pool provider), pool state (`active`/`degraded`/`standby`/`not
  configured`), capability summary (lifetime/protocols/account) and usage
  (`Active endpoints N · quota: unknown`). The ngrok control-plane tile is
  always present with the labeled `NgrokQuotaMeter` requests/bytes usage and
  meter; a provider reported `unhealthy` (from registry health or any active
  endpoint) renders `degraded` with new routes paused.
- `ProviderDetailView` renders Overview (role, protocols, endpoint lifetime,
  account, last observed hostname), Quota & usage (ngrok labeled source,
  requests/bytes/TCP/status or per-provider active endpoints + `unknown`
  quota + capability notes), Serving now (current endpoints with generation,
  health and expiry; local-only routes hide their public endpoint) and Routes
  using this provider (configured route details), Health history & selection
  (current health, auto-selection, failure mode and bounded observed-session
  health transitions; no fabricated probe timestamps), Configuration (default
  routes, retry and quota source) and provider actions only on detail: Copy
  last hostname, View routes and Audit entries. The Providers list has no
  buttons; `core.ui.ProvidersNavigation` owns list/detail back transitions.
- `ProviderQuotaEntry` now carries the provider's `EndpointHealth` (3-arg
  constructor defaults to `unknown` for compatibility); `ProviderQuotaCatalog`
  combines registered plugin health across protocol variants with active
  endpoint health, flagging any unhealthy endpoint/provider as unhealthy.
- `core.ui.AuditCategory` defines the one-tap chips All/Routes/Tokens/Auth/
  System (Routes: register/select-provider/withdraw/rotate-route/import; Tokens:
  create-gadget/revoke/rotate-directory-token/set-ngrok-token; Auth: resolve/
  redirect; System: rotate-all/kill-switch/reenable/start/stop).
  `AuditLogViewModel` pages newest-first, resets to the first page on category
  change, and exports all retained entries matching the active category with
  the existing `AuditExport` redaction. `AuditLogPanel` renders the header
  Export action (share / save file), filter chips, actor-tagged entry cards
  (`actor: ui|adb|...`), and `Load older entries`.
- Live adb sync stays on the shared store: RouterService's 1 s tick refreshes
  quota/services/ngrok state, `MainActivity` refreshes `ProvidersPanel` and
  `AuditLogPanel` from every observed snapshot on resume/poll/change, and
  `ShellControl.status` now also returns `providers` (sorted JSON with
  provider/active/health/lifetime/quota/quotaNotes) and `ngrokQuota` (labeled
  source/requests/bytes/limits/status) backed by `ShellControlProvider` reading
  `RouterService.appState()` so scripts can check degraded providers without
  opening the UI.

Alternatives considered: row buttons on provider tiles (rejected by design:
tiles are navigation only); synthesizing daily attempt counts or numeric quota
percentages for providers whose capability descriptor only has human notes
(rejected: dishonest, `quota: unknown` with notes stays); fabricating probe
timestamps/history (rejected: health history records only observed session
transitions, with honest empty state); keeping the old ascending audit page
and separate filter state (rejected: newest-first + category paging matches
"Load older entries"); exporting unfiltered entries while a chip is selected
(rejected: export follows the visible category).

Tests: `ProvidersViewModelTest`, `ProvidersNavigationTest`,
`ProviderAuditEntriesTest`, `ProvidersScreenWiringTest`, updated
`AuditLogViewModelTest`, `ProviderQuotaCatalogTest`, `ShellControlTest`,
`AuditUiWiringTest`, `NavShellWiringTest`, `AdbControlWiringTest`.
Supersedes the flat provider quota TextView and old audit panel from decision
0097 while keeping #269/#266 adb parity and honest unknown provider quotas.
