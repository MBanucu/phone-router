---
title: Status screen live-screenshot polish (#295)
description: "Status now puts a tappable Needs attention card first with since/cause details, shows quota percent/reset/local-period labels, human local+relative event times, tappable copy/open domain, a demoted kill switch below recent events, an actor/time synced badge, listening detail in Settings, and colour/CTA route health with direct route navigation."
status: accepted
date: 2026-12-18
tags: [ui, status, quotas, human-time, navigation]
type: decision
---

# Status screen live-screenshot polish (#295)

Live screenshot review of #270/#294 found the Status screen's actionable and
explanatory details buried or cryptic. #295 polishes the existing Status
surface without changing data ownership or starting any tunnel.

- `core.ui.StatusViewModel`/`StatusView` adds:
  - `StatusAttentionItem` rows with route target, problem (no endpoint,
    unhealthy/unknown, expired), since-when (endpoint issue/expiry deadline or
    disconnected gadget last-seen) and a likely cause (agent disconnected with
    gadget/last-seen, agent connected but unhealthy/expired, or no live
    session). Directory stopped/kill-switch items stay route-less and target
    Settings. `attentionText` joins item text so existing copy stays visible.
  - `RouteHealthTone` (`HEALTHY`, `WARNING`, `CRITICAL`, `EMPTY`) and a
    `routesCta` (`No routes yet -> Add route` for zero routes, `Needs
    attention ->` for partial/total failure, empty when all healthy) so 0/2 is
    red, partial is amber, all healthy is green and 0/0 is amber with a CTA.
  - `syncedLabel(snapshot, now, zone)` naming the latest change actor and
    local clock time (`synced · adb 20:09`, or `synced · no changes yet`).
- `core.ui.HumanTime` formats local clock time plus relative age (`20:09 (2m
  ago)`; date included when not the same local day) and `AppChange.renderLine`
  uses it instead of raw ISO UTC, in the supplied zone with system defaults for
  existing callers.
- `core.ui.NavigationViewModel.changeSummary` humanizes the global change
  badge (`1 new change on Status`, `3 new changes: 1 on Status, 2 on
  Settings`) and `MainActivity.renderBadge` delegates to it.
- `core.ui.NgrokQuotaViewModel` adds percent labels (`<0.01%` for non-zero
  below 0.01%, `0.00%` for zero, two decimals otherwise), a reset line
  (`resets on the 1st (UTC)`) and for local counts `counted locally since
  YYYY-MM-01` (UTC month bucket); `view(now)` is deterministic and `view()`
  uses the system clock. Parser/account methods stay unchanged for Providers.
- `MainActivity` Status layout puts the clickable Needs attention card first
  (opens the first route issue's detail, or Settings for stopped/kill switch),
  splits the directory card into a tappable domain (tap copies, long-press
  opens `https://<domain>`) and a coloured clickable route-health line (opens
  the first issue detail or Routes, creating a route when empty), labels each
  quota meter with percent/count text, shows the synced badge detail, and
  moves the smaller kill switch card below recent events. Listening address
  detail moves from Status to Settings lifecycle.
- `RoutesPanel.showDetail`/`showCreate` expose direct route detail/create
  navigation from Status; the normal Routes list/detail/editor behaviour is
  unchanged.

Alternatives considered: fabricating health-change timestamps (rejected:
endpoint issued/expiry times and gadget last-seen are honest existing data;
missing-endpoint since is shown only when a disconnected gadget last-seen is
known); keeping route health neutral (rejected: 0/n must read red/amber);
putting percentages only in the text block (rejected: meter labels keep
near-zero bars legible); adding a new Status activity (rejected: shell already
owns destinations).

Tests: `StatusViewModelTest`, `NgrokQuotaViewModelTest`, `HumanTimeTest`,
`AppChangeTest`, `NavigationViewModelTest`, updated `NavShellWiringTest`,
`RoutesScreenWiringTest`, plus existing wiring tests. Decision 0130/0131/0133.
