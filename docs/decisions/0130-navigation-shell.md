---
title: Bottom navigation shell and Status screen (#270)
description: "Plain-Java six-destination bottom navigation shell (Status, Routes, Gadgets, Providers, Audit, Settings) over the shared app state store, with a complete Status screen (directory health, domain, ngrok-only quota meter, confirmed kill switch, recent events, synced indicator) and existing sections hosted as-is on the other destinations where per-provider quota stays on Providers."
status: accepted
date: 2026-12-18
tags: [ui, navigation, status, shell, adb, state]
type: decision
---

# Bottom navigation shell and Status screen (#270)

Epic 8 (#268) splits the single overloaded activity page into six focused screens
behind a bottom navigation shell. #270 builds that shell and completes the Status
screen; #271-#274 refine Routes, Gadgets, Providers and Settings.

`MainActivity` now owns a fixed six-tab `BottomNavigationBar` built from
`AppScreen.values()` (Status, Routes, Gadgets, Providers, Audit, Settings) and a
`FrameLayout` that switches visible `ScrollView` destinations while preserving the
existing view instances and inputs. Selection state and tab labels live in
Android-free `core.ui.NavigationViewModel`: the default destination is Status,
selecting a tab marks that screen seen via `RouterService.markScreenSeen` so unread
adb badges clear, and tab labels carry `(N)` unread counts. The selected destination
survives activity recreation through `onSaveInstanceState`.

The Status screen is rendered from the shared `AppStateSnapshot` (#269) plus the
directory preference (`ServerSettings.DOMAIN_KEY` and configured bind/port) through
Android-free `core.ui.StatusViewModel`/`StatusView`. It shows:

- Directory health: running/stopped headline, green/amber/red dot, domain (or
  honest `not configured`), listening address plus `/_health ok|unavailable`, and
  healthy/total route counts with expired/missing/unhealthy routes.
- A ngrok-only quota meter card (`NgrokQuotaViewModel`) showing
  directory-counted requests / 20,000 and raw bytes / 1 GB per UTC month with
  meter bars and honest within-quota/limit-reached status (decision 0131);
  per-provider quota detail stays on Providers.
- A Needs attention card that appears only for kill-switch/stopped/route problems.
- A prominent kill switch card whose actions still go through the existing
  confirmation dialog before `RouterService.kill`, plus re-enable when engaged.
- Recent adb/UI/system events from the snapshot's bounded change list.
- A `synced` header indicator while the activity observes shared state; adb actions
  still update live through `RouterService.observeChanges` with badge, toast and
  audit refresh.

The other destinations host the existing sections moved as-is without losing
functionality: Routes has the live service list plus `RouteEditorPanel`, Gadgets has
the existing token list/create/revoke/copy/dismiss controls, Providers has the quota
view, Audit has `AuditLogPanel`, and Settings has battery exemption, Start/Stop
lifecycle and the danger-zone Rotate all/copy-directory-token/rotate-directory-token
controls. Directory-token rotation stays actor-tagged and works from both UI and
adb. A shared dark `AppTheme` supplies rounded cards/buttons/pills using platform
views only (no external dependencies), with `styles.xml` providing the dark Material
theme.

Alternatives considered: separate activities per tab (rejected: heavier back-stack
and state sharing for a single-service controller, and tab badges would duplicate
state); fragments (rejected: same single-activity goal without extra dependencies
and plain View code is simpler here); duplicating status derivation in the activity
(rejected: `StatusViewModel` is JVM-tested and keeps Android adapters thin);
fabricating quota totals or showing every provider on Status (rejected:
  Status is the ngrok control-plane meter only; per-provider detail stays on
  Providers per Michael's 2026-12-18 direction; directory-counted usage is
  decision 0131). Tests: `StatusViewModelTest`, `NavigationViewModelTest`,
  `NgrokQuotaViewModelTest`, `NgrokQuotaTest` and `NavShellWiringTest`, plus
  existing wiring tests preserved. Decisions 0097, 0124, 0127, 0131.
