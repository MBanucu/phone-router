# UI shell and screens

Epic 8 (#268) replaced the single overloaded `MainActivity` page with a
bottom navigation shell and six destinations. #270 built the shell and the
Status screen, #271 the Routes list/detail/editor screens, #272 the Gadgets
list/detail/create screens, #273 the Providers list/detail and filterable
Audit screens, and #274 the Settings screen. Epic 12 adds the seventh `Graph`
destination with the block canvas and protocol/state connection arrows
(#387 decision 0176, #388 decision 0173, #389 decision 0174, #390 decision 0175). Shared state comes from
[app-state](app-state.md) (decision 0127).

## Shell

- `BottomNavigationBar` renders the seven destinations from
  `AppScreen.values()`: Status, Graph, Routes, Gadgets, Providers, Audit,
  Settings.
  Each tab shows its centered icon above its centered label, plus `(N)` when
  that destination has unread background/adb changes; the active tab is
  accented (decision 0140).
- `core.ui.NavigationViewModel` holds the active destination (Status by
  default), reports selection changes and formats tab labels from the
  snapshot's unread counts. `MainActivity` saves the selected screen across
  activity recreation and calls `RouterService.markScreenSeen` when a tab is
  selected.
- `MainActivity` keeps one screen view per destination and swaps visibility;
  existing view instances/inputs are preserved (each screen wraps content in
  its own `ScrollView` where needed). The global header shows the
  active destination, a green `synced` pill with last-change actor/time while
  observing shared state, and the clickable humanized change badge (`No new
  changes` / `1 new change on Status` / `3 new changes: ...`).
- `AppTheme` provides the dark platform-view palette, rounded cards, pills and
  buttons without external dependencies; `app/res/values/styles.xml` sets
  `Theme.Material.NoActionBar` with the dark window/status colors.

## Status screen

`core.ui.StatusViewModel` is Android-free and renders a `StatusView` from
`AppStateSnapshot`, the configured directory domain (`ServerSettings.DOMAIN_KEY`)
and bind address/port:

- Directory health card: `Directory running` / `Directory stopped`, status dot,
  `Domain: <configured|not configured>` (configured: tap copies, long-press
  opens `https://<domain>`; not configured: hint says `Tap to configure
  domain` and tap/long-press open Settings domain), and
  `Routes healthy: healthy / total` where endpoints
  count healthy only when present, unexpired and `HEALTHY`. Route health is
  coloured by `RouteHealthTone` (healthy green, partial amber, none red, empty
  amber) with `No routes yet -> Add route` or `Needs attention ->` CTAs; tapping
  opens the first route issue's detail, or Routes (creating when empty).
  `Listening: <addr:port> · /_health ok|unavailable` is demoted to the Settings
  lifecycle card.
- Needs attention section comes first on Status as a section label only
  (never a container card): each problem is its own clickable tile with
  title, since-when/cause detail and a tap hint. Route tiles open route
  detail; degraded-provider tiles (`<provider> (provider unhealthy)`) open
  provider detail via `ProvidersPanel.showDetail`; directory stopped/kill
  switch tiles open the Settings lifecycle/danger subpage. While running,
  setup gaps also appear as tiles: `Domain not configured` (Settings domain),
  `No routes yet` (Routes create when total is zero) and `Ngrok token not
  configured` for `LOCAL_NO_TOKEN` (Settings ngrok); hidden when healthy and
  configured (decisions 0137, 0140, 0147).
- Ngrok quota meter card (Status only): `core.ui.NgrokQuotaViewModel` renders
  the selected `QuotaSource` chain (`AUTO`: OAuth -> scoped PAT -> local
  counting; Settings can select Auto/OAuth/Scoped PAT/Local). A `Source:` line
  shows account source (`ngrok account (scoped PAT|OAuth) · fetched YYYY-MM-DD
  HH:mm UTC`, or cached/offline/local fallback labels), then `metrics(now)`
  renders one stacked row per metric: full label/value/percent text above a
  full-width bar, never a detached right-floating bar (no duplicate text block
  or unlabeled bars): `Requests`, `Bytes`, `TCP` (`not tracked` locally) and
  `Period` (`resets on the 1st (UTC)`, or `since YYYY-MM-01 · resets on the 1st
  (UTC)` kept on one line) whose bar is the elapsed fraction of the current
  UTC billing month. A `Status:`
  line shows `within quota|limit reached (...)` and `Fetch error: <bounded
  token-free reason>` appears whenever the last account fetch failed (cleared
  on success; each new failure transition is audited as `ngrok-quota-error`).
  Percent labels show `<0.01%` for non-zero below 0.01% and `0.00%` for zero.
  OAuth uses interactive PKCE authorization via the browser and app-private
  refreshable tokens (#297) with no dashboard cookies. Per-provider detail
  stays on Providers. Decisions 0131, 0133, 0135, 0137, 0140 and 0141; see
  [ngrok MCP quota](../decisions/0133-ngrok-mcp-quota.md),
  [fetch fix](../decisions/0135-ngrok-mcp-quota-fetch-fix.md) and
  [Status polish](../decisions/0137-status-polish.md).
- Recent events card: snapshot change lines with human local clock + relative
  age (`20:09 (2m ago) | actor | action | summary`), never raw ISO UTC.
- Synced header pill names the latest change actor and local clock time
  (`synced · adb 20:09` or `synced · no changes yet`); the global change badge
  is humanized (`1 new change on Status`, `3 new changes: 1 on Status, 2 on
  Settings`).
- Kill switch is a muted text action footer below recent events, not a card
  or filled danger button; it still opens the existing confirmation dialog and
  re-enable appears only when engaged (decision 0147).

Live adb sync from #269/#266 is preserved: adb token/start/stop/kill/rotate
actions update the open screen, tab badge, toast and audit entry without
restart.

## Routes screen

`RoutesPanel` hosts three pages driven by `core.ui.RoutesNavigation` and
`core.ui.RoutesViewModel`, rendered from the shared `AppStateSnapshot`
`services` snapshot plus configured routes from `RouteEditorViewModel`:

- List: clickable tiles only (no edit/delete/rotate row buttons), count label,
  `+ Route` header action, and the `No routes yet` empty state. Each tile shows
  health dot/tag (healthy, unhealthy, unknown, expired, no endpoint or
  local-only), stable path, tunnel provider, generation and current endpoint;
  `local-only` routes never show a public endpoint. Offline configured routes
  still appear when the directory is stopped, and live endpoint/generation
  changes refresh the open list through the shared store.
- Detail (tap tile): back to Routes, health dot, name, `/path · protocol ·
  auth required|public`, `Edit` action, info rows (Current endpoint, Generation,
  Provider with owner, Upstream, Endpoint expires with rotate countdown, Health),
  ranked-resolution-candidate rows (loopback → hotspot/LAN → USB → overlay →
  tunnel → proxy fallback, freshly merged, filtered by shortcut mode) and
  `Rotate endpoint now` / `Test resolve` actions. Expiry/health are honest
  from the endpoint record; no probe timestamp is fabricated.
- Editor: four grouped cards — Basics (name, public path, upstream, protocol),
  Tunnel (provider, tunnel provider, resolution, tunnel owner), Handover
  (update mode, handover mode), Access (auth, local shortcuts, status, notes) —
  with helper copy, save errors, and `Delete route...` only at the bottom of
  an existing route behind an `AlertDialog` confirmation. Presets appear only
  when creating and fill the form without seeding storage.

`RouterService.rotateRoute` rotates one route's endpoint now (managed rotation
or agent `rotate-now` order), records an actor-tagged `rotate-route` audit and
Routes event, and is exposed to adb as `rotate --extra route:s:<name>` while
`list-routes` returns sorted route config JSON. `MainActivity` passes
`AppStateSnapshot` refreshes to `RoutesPanel` on observe/resume/1 s poll so
background adb changes appear live.

Tests: `RoutesViewModelTest`, `RoutesNavigationTest`, `RoutesScreenWiringTest`,
`ServiceCatalogTest`, `RouteEditorViewModelTest`/`RouteEditorWiringTest`,
`ServiceListWiringTest`, `ShellControlTest` and `AdbControlWiringTest`.
Decision 0132; supersedes the text service list and flat form from 0094/0117.

## Gadgets screen

`GadgetsPanel` hosts list, detail, create and reveal pages driven by
`core.ui.GadgetsNavigation` and `core.ui.GadgetsViewModel` from the shared
`AppStateSnapshot` gadget/token/services/presence state:

- List: clickable gadget tiles only (no edit/revoke/copy buttons), count/helper
  copy, and the token-plaintext footnote. `Add gadget` is a sticky footer
  pinned above the bottom navigation while the tile list scrolls, hidden on
  detail/create/reveal; page transitions reset the scroll to top. Tiles show
  a status dot/pill (`connected`, `offline`, `revoked`), provider, masked
  token id and last seen.
- Detail (tap tile): back to Gadgets, status dot/name/subtitle/pill,
  `Connection & token` card (Session, Snapshot, Token id, Token created,
  Default provider) and `Routes & endpoint` card listing endpoints owned by
  the gadget plus Current endpoint, Generation, Endpoint expires and Health.
  Actions live only on detail: `Copy token id` (masked id, never a secret),
  `Audit entries` (dialog of gadget/owned-service audit rows) and
  `Revoke gadget...` (confirmed `AlertDialog`, returns to list). `local-only`
  routes hide their public endpoint.
- Create: `Add gadget` opens name + default provider form with `Stable
  identity: routes register under this name.` helper and `Create token`;
  `core.ui.GadgetCreateFormValidator` rejects blank/control names and caps at
  64 characters fail-closed. UI creation shows the shared one-time
  `revealedGadgetToken` on a reveal page with `Copy token` and `Dismiss new
  token`; dismissing/back clears it. adb creation never reveals in UI and no
  plaintext is written to logs or files.
- Live sync: `GadgetPresence` (agent WSS connected + last seen) and token
  creation origin flow into the snapshot; `MainActivity` refreshes the panel
  on observe/resume/1 s poll, so adb create/revoke and agent connect/
  disconnect update the open list/detail without restart. Directory token
  copy/rotate remains in Settings' danger zone.

Tests: `GadgetsViewModelTest`, `GadgetsNavigationTest`,
`GadgetCreateFormValidatorTest`, `GadgetAuditEntriesTest`,
`GadgetsScreenWiringTest`, updated `TokenManagementViewModelTest` and
`TokenManagementWiringTest`/`NavShellWiringTest`. Decision 0134; supersedes
the flat Gadgets screen from #270 while keeping #269/#266 adb parity.

## Providers screen

`ProvidersPanel` hosts list and detail pages driven by
`core.ui.ProvidersNavigation` and `core.ui.ProvidersViewModel` from the shared
`AppStateSnapshot` quota/services/ngrok meter state:

- List: clickable provider tiles only (no buttons), count/helper copy and a
  navigation-only footnote. Each tile shows state dot/pill
  (`active`/`degraded`/`standby`/`not configured`), title, capability summary
  (lifetime, protocols, account) and usage (`Active endpoints N · quota:
  unknown`). The ngrok control-plane tile carries the labeled
  `NgrokQuotaMeter` requests/bytes compact usage plus a meter bar. A provider
  whose registry or active-endpoint health is `unhealthy` renders `degraded`
  with new routes paused.
- Detail (tap tile): back to Providers, state dot/header/pill, optional
  Degraded notice, and cards Overview (role, protocols, endpoint lifetime,
  account, last observed hostname), Quota & usage (ngrok source/requests/
  bytes/TCP/status rows or per-provider active endpoints + `unknown` quota +
  capability notes), Serving now (current endpoints with generation, health,
  expiry and local-only public-endpoint hiding) plus Routes using this
  provider (configured route details), Health history & selection (current
  health, auto-selection, failure mode, observed-session health transitions
  or honest empty state) and Configuration (default routes, retry, quota
  source). Actions live only on detail: `Copy last hostname` (disabled when
  none observed), `View routes` (jumps to Routes) and `Audit entries` dialog
  filtered to related services/provider decisions.
- Live sync: `MainActivity` refreshes `providersPanel` on observe/resume/1 s
  poll from the shared snapshot; `RouterService` keeps quota/health and
  ngrok state fresh on its 1 s tick and clears quota on stop. adb
  `status` returns `providers` (sorted JSON with provider/active/health/
  lifetime/quota/quotaNotes) and `ngrokQuota` (labeled source/requests/bytes/
  limits/status) from `RouterService.appState()` for shell parity.

Tests: `ProvidersViewModelTest`, `ProvidersNavigationTest`,
`ProviderAuditEntriesTest`, `ProvidersScreenWiringTest`, updated
`ProviderQuotaCatalogTest` and `ShellControlTest`. Decision 0136; supersedes
the flat provider quota view from #270/0097.

## Audit screen

`AuditLogPanel` renders from `core.ui.AuditLogViewModel`:

- Header `Export` action opens share (`Intent.ACTION_SEND` text/plain
  chooser) or app-specific file save (`Files.writeString` to
  `AuditLogViewModel.EXPORT_FILE_NAME`), both using redacted `exportText()`
  of all retained entries matching the active category.
- One-tap category chips `All / Routes / Tokens / Auth / System`
  (`core.ui.AuditCategory`): Routes covers register/select-provider/withdraw/
  rotate-route/import, Tokens covers create-gadget/revoke/
  rotate-directory-token/set-ngrok-token, Auth covers resolve/redirect,
  System covers rotate-all/kill-switch/reenable/start/stop. Changing category
  resets to the newest page.
- Entries render newest-first as cards with action wire value, ISO UTC time,
  service/generation, an explicit `actor: <actor>` tag (`ui`, `adb`, gadget/
  agent identities) and optional reason; `Load older entries` pages older rows
  until `hasNext` is false. Background adb actions write actor-tagged audit
  rows and refresh the open panel via the shared store observer.

Tests: `AuditLogViewModelTest`, `AuditExportTest`, `AuditUiWiringTest`,
`ProvidersScreenWiringTest`. Decision 0136; supersedes the old ascending page
from 0097.

## Settings screen

`SettingsPanel` follows the list-tile pattern: the root is clickable section
tiles only, each opening a focused subpage with its controls, back link and
scroll reset. State comes from Android-free `SettingsNavigation`,
`SettingsListTile` and `SettingsViewModel`/`SettingsView` plus the shared
`AppStateSnapshot` (decision 0138):

- List tiles (no buttons/switches/inputs on the list): `Reliability` (battery
  + restart state), `ADB control surface` (shell-uid guarded commands),
  `Ngrok account usage` (source + token saved/not set), `Ngrok domain`
  (configured domain or `Not configured`), `Directory lifecycle`
  (Running/Stopped/Kill switch engaged) and `Danger zone`.
- Reliability subpage: battery exemption shows a status dot, granted/not
  granted copy, a pill and the request button only while missing;
  `Restart on boot` is a persisted `BootRestartPreference` switch
  (`boot_restart_enabled`, default enabled) gating `BootReceiver` alongside the
  persisted running flag and kill switch; `Foreground notification` is a
  checked disabled platform switch because the foreground service requires it.
- ADB control surface subpage: explains the shell-uid guard and UI/adb parity,
  shows monospaced selectable examples from `SettingsViewModel.adbCommands()`
  (including route create/update/delete and `set-domain`) using the real
  `content://dev.mbanucu.phonerouter.control` `content call`
  commands, and `Copy commands` copies them to the clipboard.
- Ngrok account usage subpage keeps the quota-source spinner
  (Auto/OAuth/Scoped PAT/Local counting), Save action, OAuth status text,
  Connect ngrok OAuth / Revoke / clear OAuth actions, token saved/missing
  status, password token field, Save/Clear actions and pushed-token-file import
  hint; Ngrok domain keeps the domain field/Save and Directory lifecycle keeps
  Start/Stop plus the `Listening: <addr:port> · /_health ok|unavailable` detail.
- Danger zone subpage: `Directory token` explains the blast radius and has
  Copy directory token plus confirmed `Rotate...`, `Leak-rotate...` and `Kill
  switch` actions with re-enable visible only while engaged. Each dialog
  spells out its blast radius before running.
- Live sync: `SettingsPanel.refresh(snapshot)` recomputes the view model on
  every observe/resume/1 s refresh; the list redraws live summaries and an open
  subpage updates status/enabled/visibility in place without dropping typed
  input, so adb actions appear without restart.

Tests: `SettingsNavigationTest`, `SettingsViewModelTest`,
`BootRestartPreferenceTest`, `SettingsScreenWiringTest`, updated
`NavShellWiringTest`, `BatteryBootWiringTest`, `NgrokMcpWiringTest`,
`KillSwitchWiringTest`, `TokenManagementWiringTest` and
`GadgetsScreenWiringTest`. Decision 0138.

## Graph screen

`GraphPanel` hosts the directory network graph blocks in a `ScrollView` with
headline, block/service/connection summary, canvas and footnote, plus the
connection-arrow diagram (decisions 0176 and 0173). `core.ui.GraphCanvasViewModel`
maps `NetworkGraph` nodes into sections in node-kind order (device, gadget,
service, route, lease, provider, process) with block kind labels, detail text
and canvas tones from state and health; service blocks summarize public path,
origin, upstream or protocol. `core.ui.GraphCanvasLayout` computes
deterministic columns and non-overlapping boxes within the viewport width;
the Android `GraphCanvasView` measures its height from the layout and draws
rounded blocks and clipped text on `Canvas`. An empty graph shows the
empty-state text instead of the canvas.

`GraphPanel` also refreshes the directory network block diagram from
`core.ui.GraphDiagramLayout` and `GraphDiagramView` every tick from
`RouterService.directoryGraph()`, which returns a `RouterHandler.networkGraph()`
snapshot or empty when the directory is stopped or building fails. Blocks are
grouped in vertical kind bands with a `kind · state` subtitle; each
connection arrow carries a `<protocol> · <state>` label chip, a state colour
(green live, amber idle, red disconnected/expired, muted unknown) and one
arrowhead for `forward` or two for `bidirectional`. A stopped directory clears
the diagram and shows the stopped hint; a graph with no connections adds the
empty hint. The summary line states block and connection counts. Tapping a
diagram block or arrow opens a detail page (decision 0174). Live updates
(#390, decision 0175) push directory event changes from `RouterService`
`observeDirectoryGraph` to `GraphPanel.refresh` while the activity is
resumed, with the 1 s tick snapshot as fallback; `GraphDiagramView` skips
layout and redraw when the graph content is unchanged. Design/accessibility
work (#391, decision 0178) adds the full diagram content description, scaled
canvas text and 24 dp tap slop in `GraphDiagramView`, a clickable `Blocks and
connections` list under the diagram in `GraphPanel`, grouped detail rows and
back/link descriptions in `GraphDetailPanel`, and the worded colour legend.
Phone SSH service visibility (#399, decision 0182) adds the `sshd` process
block summary from its address and exposes the service origin/address and
public host-key fingerprint on service and process detail pages without
tokens or private keys.

## Destinations

| Destination | Current screen |
| --- | --- |
| Status | Needs attention first, directory/domain/route health, ngrok-only quota meter, recent events, compact kill switch |
| Routes | `RoutesPanel` list/detail/editor (#271) |
| Gadgets | `GadgetsPanel` list/detail/create/reveal (#272) |
| Providers | `ProvidersPanel` list/detail with per-provider quota/health (#273) |
| Graph | `GraphPanel` block canvas, protocol/state connection arrows, detail pages, live updates and accessible target list (#387-#391) |
| Audit | `AuditLogPanel` category filters, actor tags, redacted export (#273) |
| Settings | `SettingsPanel` section tiles/subpages (#274) |

Tests: `StatusViewModelTest`, `NavigationViewModelTest`,
`NgrokQuotaViewModelTest`, `NgrokQuotaTest`, `HumanTimeTest`, `AppChangeTest`,
`NavShellWiringTest`, `NgrokMcpWiringTest`,
`RoutesViewModelTest`, `RoutesNavigationTest`, `RoutesScreenWiringTest`,
`GadgetsViewModelTest`, `GadgetsNavigationTest`, `GadgetsScreenWiringTest`,
`ProvidersViewModelTest`, `ProvidersNavigationTest`,
`ProviderAuditEntriesTest`, `ProvidersScreenWiringTest`,
`SettingsNavigationTest`, `SettingsViewModelTest`,
`BootRestartPreferenceTest`, `SettingsScreenWiringTest`,
`GraphDiagramLayoutTest`, `GraphCanvasViewModelTest`, `AppScreenTest`,
`GraphScreenWiringTest`, `GraphCanvasWiringTest`, `GraphAccessibilityTest`,
`GraphDetailWiringTest`, with existing
`AdbControlWiringTest`/`KillSwitchWiringTest`/`AuditUiWiringTest`/
`TokenManagementWiringTest`/`ServiceListWiringTest`/`RouteUiWiringTest`/
`BatteryBootWiringTest` still green. Decisions 0140, 0138, 0137, 0136, 0134,
0133, 0132, 0130, 0131, 0127, 0124, 0097.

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
- Settings stores the normalized ngrok host (`directory_domain`) and the ngrok
  MCP scoped token (`ngrok_access_token`, app-private; never logged or shown
  after entry). Pushing a token file to
  `Android/data/dev.mbanucu.phonerouter/files/ngrok-token` (example `adb push
  ngrok-token /sdcard/Android/data/dev.mbanucu.phonerouter/files/ngrok-token`
  shown in Settings) is imported on app start/resume by `NgrokTokenStore` and
  `NgrokTokenImporter`, stored app-privately, and deleted after a successful
  save. Status shows the host or `not configured` and computes route health
  from real services.
- `QuotaSource` SPI implementations: `OAuthQuotaSource` (interactive PKCE
  OAuth with app-private access/refresh tokens, expiry/401 refresh and
  revoke/clear, #297), `PatQuotaSource` (app-private scoped token +
  `NgrokMcpClient`), `LocalQuotaSource` (directory counter); `QuotaSourceSelection` stores
  `auto|oauth|pat|local` under `quota_source`, with `AUTO` ordering
  OAuth -> scoped PAT -> local and explicit choices falling back local.
  `RouterService` runs `NgrokQuotaMonitor` chain reads on a single daemon
  executor (start, token/source change, 5-minute refresh, 1-minute retry),
  persists last successful `NgrokAccountUsage` + source kind + `fetched_at`
  through `NgrokQuotaCacheStore`, publishes `NgrokQuotaMeter` into shared
  state, and discards stale results if token or chain selection changes
  mid-fetch. `NgrokQuotaViewModel` labels `OAUTH`/`CACHED_OAUTH`,
  `SCOPED_PAT`/`CACHED_SCOPED_PAT`, `LOCAL_SELECTED`, `LOCAL_NO_TOKEN` and
  `LOCAL_OFFLINE` sources and appends `Fetch error:` when present; failures
  are logged and audited (`ngrok-quota-error`) rather than silently hidden.
  SettingsPanel's Ngrok account usage subpage has a quota-source spinner +
  Save button, OAuth status text (pending, connected, not connected and
  persistent token-free `OAuth: failed - <reason>`), Connect ngrok OAuth
  (opens the PKCE authorization page in the browser and waits for the
  loopback callback, preferring port 18787 and falling back to a free
  loopback port when occupied) and Revoke / clear OAuth (clears app-private
  tokens and cached quota). Decisions 0133, 0135, 0141 and 0146.
