# UI shell and screens

Epic 8 (#268) replaced the single overloaded `MainActivity` page with a
bottom navigation shell and six destinations. #270 builds the shell and the
Status screen; #271-#274 refine the other screens. Shared state comes from
[app-state](app-state.md) (decision 0127).

## Shell

- `BottomNavigationBar` renders the fixed six destinations from
  `AppScreen.values()`: Status, Routes, Gadgets, Providers, Audit, Settings.
  Each tab shows its label plus `(N)` when that destination has unread
  background/adb changes; the active tab is accented.
- `core.ui.NavigationViewModel` holds the active destination (Status by
  default), reports selection changes and formats tab labels from the
  snapshot's unread counts. `MainActivity` saves the selected screen across
  activity recreation and calls `RouterService.markScreenSeen` when a tab is
  selected.
- `MainActivity` keeps one `ScrollView` per destination and swaps visibility;
  existing view instances/inputs are preserved. The global header shows the
  active destination, a green `synced` pill while observing shared state, and
  the existing clickable change badge (`No new changes` / `New changes: N -
  ...`).
- `AppTheme` provides the dark platform-view palette, rounded cards, pills and
  buttons without external dependencies; `app/res/values/styles.xml` sets
  `Theme.Material.NoActionBar` with the dark window/status colors.

## Status screen

`core.ui.StatusViewModel` is Android-free and renders a `StatusView` from
`AppStateSnapshot`, the configured directory domain (`ServerSettings.DOMAIN_KEY`)
and bind address/port:

- Directory health card: `Directory running` / `Directory stopped`, status dot,
  `Domain: <configured|not configured>`, `Listening: <addr:port> · /_health
  ok|unavailable`, and `Routes healthy: healthy / total` where endpoints count
  healthy only when present, unexpired and `HEALTHY`.
- Ngrok quota meter card (Status only): `core.ui.NgrokQuotaViewModel` renders
  directory-counted `Requests: N / 20,000`, `Bytes: X / 1 GB` and
  `Status: within quota|limit reached (...)` with two meter bars
  (`requestPermille`/`bytePermille`); note text clarifies only ngrok
  control-plane traffic counts. Per-provider capability detail stays on
  Providers. See [ngrok quota accounting decision](../decisions/0131-ngrok-quota-accounting.md).
- Needs attention card: shown only when the kill switch is engaged, the
  directory is stopped, or routes are missing/unhealthy/expired.
- Kill switch card: prominent red action that still opens the existing
  confirmation dialog; re-enable appears only when engaged.
- Recent events card: snapshot change lines (`time | actor | action | summary`).

Live adb sync from #269/#266 is preserved: adb token/start/stop/kill/rotate
actions update the open screen, tab badge, toast and audit entry without
restart.

## Destinations before #271-#274

| Destination | Hosted existing section in #270 |
| --- | --- |
| Status | Directory health, ngrok-only quota meter, kill switch, recent events |
| Routes | Service list (`servicesView`) + `RouteEditorPanel` |
| Gadgets | Token list/view, gadget create/revoke/copy/dismiss controls |
| Providers | Provider quota view (`quotaView`) |
| Audit | `AuditLogPanel` (paginated view, share/file export) |
| Settings | Domain config, battery exemption, Start/Stop lifecycle, Rotate all, copy/rotate directory token |

Tests: `StatusViewModelTest`, `NavigationViewModelTest`,
`NgrokQuotaViewModelTest`, `NgrokQuotaTest`, `NavShellWiringTest`, with existing
`AdbControlWiringTest`/`KillSwitchWiringTest`/`AuditUiWiringTest`/
`TokenManagementWiringTest`/`ServiceListWiringTest`/`RouteUiWiringTest`/
`BatteryBootWiringTest` still green. Decisions 0130, 0131, 0127, 0124, 0097.

## Quota accounting

- `core.ngrok.NgrokQuotaTracker` counts requests and bytes per UTC month,
  persists to `NgrokUsageStore` (`ngrok_usage_month/requests/bytes` in
  `settings` prefs) only on dirty flush, and rolls over to zero on a new month.
- `NgrokTrafficClassifier` accepts only loopback peer requests carrying
  `X-Forwarded-For` or matching the configured public host
  (`Host`/`X-Forwarded-Host`); `NgrokUsageListener` implements
  `HttpServer.TrafficListener` and `HttpServer` counts raw bytes for the whole
  connection (request, response and streamed WebSocket/SSE bytes).
- `RouterService` wires the listener into the loopback `HttpServer`, publishes
  `AppStateSnapshot.ngrokQuota` on the 1 s tick and stop, and reloads persisted
  usage on create.
- Settings stores the normalized ngrok host (`directory_domain`); Status shows
  the host or `not configured` and computes route health from real services.
