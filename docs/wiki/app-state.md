# App state store

Shared UI/adb state lives in Android-free `core.state.AppStateStore`
(decision 0127, issue #269). It is the single source of truth for the Epic 8
screens and the shell-only adb surface until the screen split lands.

## Contracts

-   `AppStateSnapshot` is immutable and carries running/kill-switch state,
  `ServiceListSnapshot`, `ProviderQuotaSnapshot`, the current
  `NetworkGraph` (`updateGraph` publishes it without events or badges for the
  `Graph` canvas, #387), `NgrokQuotaMeter` (labeled
  QuotaSource live/cached account usage or local-count fallback with cache
  timestamp and optional bounded fetch error), token view, gadget summaries
  (masked non-secret token id and creation origin), `GadgetPresence` (connected
  + last seen), bounded recent
  `AppChange` entries (newest first, max 20), per-screen unread badge counts
  and the change sequence.
- `AppChange` carries a monotonic sequence, timestamp, `ChangeActor`
  (`ui`, `adb`, `system`), destination `AppScreen` (`Status`, `Routes`,
  `Gadgets`, `Providers`, `Audit`, `Settings`), stable action and secret-free
  summary. `renderLine()` is the humanized Status recent-events line (local
  clock + relative age via `core.ui.HumanTime`); `NavigationViewModel.changeSummary`
  humanizes unread counts for the global badge (decision 0137).
- Observers receive immutable snapshots after state locks release; failing
  observers are logged and never block other observers or callers. I/O runs
  outside store locks.
- Mutations are actor-tagged: `createGadgetToken`, `revokeGadget`,
  `rotateDirectoryToken`, `routeCreated`/`routeUpdated`/`routeDeleted`,
  `directoryDomainSaved`, directory lifecycle, kill switch and leak rotation.
  Route mutations audit `create-route`/`update-route`/`delete-route` on the
  Routes screen; domain saves audit `set-domain` on Settings (decision 0148).
  Lifecycle transitions are idempotent: starting an already running or
  stopping an already stopped directory, or repeating kill/re-enable with no
  state change, records no duplicate event or audit row (decision 0147).
  Service state refreshes (`updateServices`, `updateQuota`,
  `updateGadgetPresence`, `refreshTokens`, `dismissRevealedGadgetToken`)
  publish state without adding events or badges.
- Token creation origin comes from `SqliteAuditDao.findLatest(CREATE_GADGET,
  gadget)` through `GadgetTokenOriginSource`; token ids are masked suffixes
  from `GadgetToken.displayId` and never the full hash or plaintext.
- Only `ChangeActor.UI` gadget creation reveals plaintext in shared token
  state; `ChangeActor.ADB` returns plaintext only in the provider result and
  never adds it to events, badges or logs.
- Actor-tagged audit entries: gadget issue/revoke and directory-token rotation
  record `row.actor` from the acting caller (`ui` or `adb`); directory
  start/stop also record actor-tagged `start`/`stop` audit actions, and
  `set-ngrok-token` records `ngrok MCP token updated (redacted)` without the
  token value, `ngrok-quota-error` records a new bounded ngrok MCP quota
  fetch failure transition (`actor=system`, `service=ngrok`, no repeats per
  tick), and route/domain CRUD records actor-tagged route and Settings audit
  rows (decision 0148). Existing kill-switch/leak/emergency audit paths remain
  unchanged.

## Production wiring

`RouterService` owns the process-wide `AppStateStore` and audit sink
(`SqliteAuditDao` while running), exposes `appState()` and
`observeChanges(observer)` and forwards all token/lifecycle operations from
`MainActivity` (`ChangeActor.UI`) and `ShellControlProvider`
(`ChangeActor.ADB`) to the store. Its 1 s tick refreshes gadget presence from
`AgentService.isConnected`/`lastSeen` (`AgentEndpoint`/`AgentSession` record
activity) and clears presence on stop/detach. `MainActivity` renders the six
bottom navigation destinations from the snapshot on resume/observation/1 s
poll; tab badges and the global badge (`New changes: N - <Screen> count`)
clear per destination or all at once, and recent events show on Status and in
the Audit screen. An adb-originated change while open posts a toast from
`announceAdbChanges`.

  `AppStateSnapshot` also carries `NgrokQuotaMeter`: real/cached ngrok MCP
  account usage or labeled local-count fallback with timestamp and optional
  bounded fetch error (decisions 0131, 0133 and 0135). The shell, Status,
  Routes, Gadgets, Providers, Audit and Settings screens are in
  [ui-shell](ui-shell.md) (decisions 0130, 0132, 0134, 0136, 0137 and 0138).
  Settings follows section tiles/subpages and refreshes controls from the same
  snapshot so adb changes sync live. Provider quota entries carry combined
  registry/endpoint health so Providers marks unhealthy providers degraded and
  refreshes live on the 1 s tick; Audit rows stay actor-tagged
  (`ui`/`adb`/gadget) and refresh the open panel when background adb changes
  arrive.

Details in [adb-control](adb-control.md) and [architecture](architecture.md);
decision 0127.
