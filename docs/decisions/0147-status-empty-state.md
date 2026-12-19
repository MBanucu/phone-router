---
title: Status empty-state attention tiles, stacked quota bars and lifecycle dedupe (#318)
description: "Status empty state now surfaces missing domain, routes and ngrok token as Needs-attention tiles with deep links, unconfigured domain taps configure instead of copy, quota text stacks above full-width bars without Period wrapping, duplicate lifecycle transitions record once, and kill switch is a muted footer line."
status: accepted
date: 2026-12-19
tags: [ui, status, quotas, lifecycle, empty-state]
type: decision
---

# Status empty-state attention tiles, stacked quota bars and lifecycle dedupe (#318)

Live-screenshot review of the empty Status screen found setup gaps invisible
to Needs attention, misleading copy affordances on an unconfigured domain,
disconnected right-floating quota bars with wrapping Period text, duplicate
ui/system start events, and an over-prominent kill switch. This builds on
decisions 0137 and 0140 without changing data ownership or starting tunnels.

## Behavior

- `core.ui.StatusAttentionTarget` names tile destinations: route/provider,
  Settings list/domain/ngrok/danger/lifecycle subpages, and Routes create.
  `StatusAttentionItem` carries the target alongside optional route/provider
  names (the legacy four-argument constructor derives route/provider/Settings)
  and validates inconsistent targets fail-closed.
- `StatusViewModel` emits setup-gap tiles while the directory is running and
  not killed: `Domain not configured` (Settings domain), `No routes yet`
  (Routes create when total routes are zero), and `Ngrok token not configured`
  when the quota meter source is `LOCAL_NO_TOKEN` (Settings ngrok). Route and
  provider issue tiles stay first; `StatusView.domainConfigured()` drives the
  domain hint.
- `MainActivity` makes the domain hint say `Tap to configure domain` when
  empty and opens the Settings domain subpage from tap/long-press instead of
  attempting copy; configured domains keep tap-to-copy and long-press-open.
  Attention tiles deep-link via `SettingsPanel.showPage(page)` or
  `RoutesPanel.showCreate()`.
- Quota metric rows stack the full label/value/percent line above a
  full-width 8 dp meter instead of reserving a right edge for a disconnected
  72 dp bar; local Period text is shortened to
  `since YYYY-MM-01 · resets on the 1st (UTC)` so it stays on one line.
- `AppStateStore` lifecycle transitions are idempotent: repeated
  `directoryStarted`/`directoryStopped`/`killSwitchEngaged`/
  `directoryReenabled` calls with no state change emit no duplicate event or
  audit row, so UI/activity restarts and system/boot starts cannot double-log
  `start` events.
- Status renders the kill switch as a muted text action footer below Recent
  events with no card, section label, description or filled danger button;
  re-enable still appears when engaged, and Settings Danger zone keeps the
  full confirmed controls.

Alternatives considered: keeping raw `not configured` copy behavior
(rejected: copying nothing is misleading); only surfacing gaps when zero
routes exist (rejected: missing domain/token still matters); keeping a
right-aligned bar with smaller text (rejected: bar stays visually detached
and wrapping returns on narrow screens); deduping recent-event lines in the
renderer (rejected: audit rows and badges would still duplicate; store-level
idempotency fixes all consumers); removing kill switch from Status entirely
(rejected: quick emergency access remains useful, just de-emphasized).

Tests: `StatusViewModelTest`, `NgrokQuotaViewModelTest`, `AppStateStoreTest`,
updated `NavShellWiringTest`, `NgrokMcpWiringTest`,
`SettingsScreenWiringTest`; decisions 0130/0137/0140/0127.
