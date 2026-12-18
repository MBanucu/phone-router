---
title: Settings section tiles and confirmed subpages (#274)
description: "Settings renders clickable section tiles only (Reliability, ADB control surface, Ngrok account usage, Ngrok domain, Directory lifecycle, Danger zone) that open focused subpages with the controls, back navigation and scroll reset; reliability switches, copyable adb commands, preserved ngrok token/quota-source selection and confirmed danger actions all sync live from shared state."
status: accepted
date: 2026-12-18
tags: [ui, settings, adb, battery, boot, ngrok, danger-zone, state]
type: decision
---

# Settings section tiles and confirmed subpages (#274)

History: originally numbered 0136; renumbered to 0137 after #273 claimed 0136 on main and to 0138 after #295 claimed 0137.

Epic 8 (#268) splits the overloaded single page into depth-first screens.
Michael directed that Settings follow the same list-tile pattern as Routes and
Gadgets instead of a long settings form: the root is clickable section tiles
only, and each section's controls live on its own subpage.

- `SettingsPanel` uses Android-free `core.ui.SettingsNavigation`,
  `SettingsListTile` and `SettingsViewModel`/`SettingsView`.
  `SettingsNavigation` owns the `LIST` and six subpages (`RELIABILITY`,
  `ADB_SURFACE`, `NGROK`, `DOMAIN`, `LIFECYCLE`, `DANGER`) with deterministic
  `back()` to the list.
- List: clickable full-row section tiles only (no buttons, switches, inputs,
  spinners or alert dialogs on the list), each with a live one-line summary
  from `SettingsView.listTiles()`: battery/restart state, shell-uid guarded
  commands, quota source + token saved/not set, configured domain or
  `Not configured`, directory running/stopped/kill-switch state, and
  `Directory token · leak-rotate · kill switch` for the danger zone. Tapping a
  tile resets scroll to top and opens its subpage; the back link returns to the
  list with scroll reset.
- Reliability subpage: battery exemption shows a status dot, `Battery
  exemption`, granted/not-granted copy from `BatteryExemptionStatus`, a pill
  and the request button only while exemption is missing. `Restart on boot` is
  a persisted switch backed by `core.BootRestartPreference`
  (`boot_restart_enabled`, default enabled) that gates `BootReceiver` alongside
  the existing `service_was_running` and kill-switch checks. `Foreground
  notification` is a checked platform switch that stays disabled because
  Android requires the ongoing notification for the foreground service.
- ADB control surface subpage: explains the shell-uid guard and existing
  UI/adb parity, shows monospaced selectable examples from
  `SettingsViewModel.adbCommands()` using the real
  `content://dev.mbanucu.phonerouter.control` `content call` commands, and has
  `Copy commands` copying them to the clipboard.
- Ngrok account usage subpage: preserves the existing quota-source spinner
  (Auto/OAuth/Scoped PAT/Local counting), Save action, token saved/missing
  status, password token field, Save/Clear actions and pushed-token-file import
  hint. The Ngrok domain subpage keeps the normalized domain field and Save;
  the Directory lifecycle subpage keeps Start/Stop.
- Danger zone subpage: `Directory token` explains the blast radius and offers
  Copy directory token plus confirmed `Rotate...` (invalidates every resolve
  client/browser session until re-enrollment), `Leak-rotate...` (managed
  tunnels rotate immediately, agents receive rotate-now, old endpoints retire
  immediately) and `Kill switch` (stops tunnels, signals agents, stops the
  directory until re-enable). Re-enable appears only while the kill switch is
  engaged. Every dangerous action uses an `AlertDialog` confirmation whose text
  spells out its blast radius.
- Live sync: `SettingsPanel.refresh(snapshot)` recomputes the view model on
  every observe/resume/1 s refresh. On the list it redraws fresh tile
  summaries; on an open subpage it updates enabled/visibility/status controls
  in place without rebuilding inputs, so adb start/stop, directory-token
  rotation, leak rotate, kill switch and re-enable appear without restart while
  a typed token or domain is preserved.

Alternatives considered: keeping the flat settings layout from #270 or the
single long scroll (rejected by Michael's 2026-12-18 direction: Settings is
too dense, so list tiles go to focused subpages); leaving the boot restart
switch decorative (rejected: `BootRestartPreference` persists it and
`BootReceiver` fails closed when off); making the foreground notification
switch toggleable (rejected: Android requires the ongoing notification for
`startForeground`); rotating the directory token or leak-rotating without a
confirmation (rejected: dangerous actions stay behind confirmed dialogs);
placing ngrok/domain/lifecycle controls on another screen (rejected: "no
functionality loss" keeps them as Settings subpages); rebuilding subpages on
every 1 s refresh (rejected: would drop typed token/domain input).

Tests: `SettingsNavigationTest`, `SettingsViewModelTest`,
`BootRestartPreferenceTest`, `SettingsScreenWiringTest`, updated
`NavShellWiringTest`, `BatteryBootWiringTest`, `NgrokMcpWiringTest`,
`KillSwitchWiringTest`, `TokenManagementWiringTest` and
`GadgetsScreenWiringTest`. Supersedes the flat Settings destination described
in #270 while keeping #266/#269 adb parity and directory-token danger-zone
controls. Decisions 0096, 0120, 0124, 0127, 0133.
