---
title: Problem tiles, merged quota rows and centered bottom nav (#306)
description: "Status renders Needs attention as a section label plus one tappable tile per problem with since/cause and route/provider/settings targets; the ngrok quota card shows one inline row per metric plus a Period row with elapsed billing-month bar; bottom navigation centers each icon above its label."
status: accepted
date: 2026-12-19
tags: [ui, status, quotas, navigation, providers]
type: decision
---

# Problem tiles, merged quota rows and centered bottom nav (#306)

Live-screenshot follow-up to #295/#304 in Epic 8. Three Status/shell polish
changes without changing data ownership or starting any tunnel.

- `core.ui.StatusAttentionItem` now carries `routeName`, `providerName`,
  `title` and `detail` (with `targetsRoute`/`targetsProvider`/`text`).
  `StatusViewModel` emits one item per problem: route issues retain since/cause
  detail, directory stopped/kill switch target Settings, and an
  `EndpointHealth.UNHEALTHY` provider entry becomes
  `<provider> (provider unhealthy)` with a likely cause and provider target.
  `MainActivity` renders the `NEEDS ATTENTION` section label directly on the
  page followed by one clickable card tile per item (no outer attention
  container card); tapping opens route detail, provider detail
  (`ProvidersPanel.showDetail`) or Settings.
- `core.ui.NgrokQuotaMetric` models one quota row (`label`, `value`, `percent`,
  `permille`, `text`). `NgrokQuotaViewModel` separates `sourceLine()` and
  `summaryText()` (status plus fetch error, no metric text) from
  `metrics(now)`: one row each for Requests, Bytes, TCP (honest `not tracked`
  locally) and Period. The Period row's bar is the elapsed fraction of the
  current UTC billing month (`periodPercentText`/`periodPermille`). The old
  combined `view(now)` text block is removed; `MainActivity` renders each row
  with its label/value/limit/percent text and progress bar inline on the same
  horizontal row.
- `BottomNavigationBar` centers each tab icon (`Gravity.CENTER` along with its
  label) so the icon sits centered above the label instead of left-aligned.

Alternatives considered: keeping a container card and stacking text lines
inside (rejected: each problem is independently tappable and scannable);
putting metric text in a block plus separate unlabeled bars (rejected:
duplicate information and no label/bar pairing); using day-of-month as the
period fraction (rejected: wrong for months of different lengths; millisecond
elapsed over the actual UTC month is exact); adding a Period text line without
its own bar (rejected: the elapsed fraction is easiest to read as a bar like
the quota metrics).

Tests: `StatusViewModelTest`, `NgrokQuotaViewModelTest`, updated
`NavShellWiringTest` and `NgrokMcpWiringTest`, plus existing wiring tests.
Decisions 0130/0131/0137.
