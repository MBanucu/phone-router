# App state store

Shared UI/adb state lives in Android-free `core.state.AppStateStore`
(decision 0127, issue #269). It is the single source of truth for the Epic 8
screens and the shell-only adb surface until the screen split lands.

## Contracts

- `AppStateSnapshot` is immutable and carries running/kill-switch state,
  `ServiceListSnapshot`, `ProviderQuotaSnapshot`, token view, gadget summaries,
  bounded recent `AppChange` entries (newest first, max 20), per-screen unread
  badge counts and the change sequence.
- `AppChange` carries a monotonic sequence, timestamp, `ChangeActor`
  (`ui`, `adb`, `system`), destination `AppScreen` (`Status`, `Routes`,
  `Gadgets`, `Providers`, `Audit`, `Settings`), stable action and secret-free
  summary. `renderLine()` is the Status recent-events line.
- Observers receive immutable snapshots after state locks release; failing
  observers are logged and never block other observers or callers. I/O runs
  outside store locks.
- Mutations are actor-tagged: `createGadgetToken`, `revokeGadget`,
  `rotateDirectoryToken`, directory lifecycle, kill switch and leak rotation.
  Service state refreshes (`updateServices`, `updateQuota`, `refreshTokens`,
  `dismissRevealedGadgetToken`) publish state without adding events or badges.
- Only `ChangeActor.UI` gadget creation reveals plaintext in shared token
  state; `ChangeActor.ADB` returns plaintext only in the provider result and
  never adds it to events, badges or logs.
- Actor-tagged audit entries: gadget issue/revoke and directory-token rotation
  record `row.actor` from the acting caller (`ui` or `adb`); directory
  start/stop also record actor-tagged `start`/`stop` audit actions. Existing
  kill-switch/leak/emergency audit paths remain unchanged.

## Production wiring

`RouterService` owns the process-wide `AppStateStore` and audit sink
(`SqliteAuditDao` while running), exposes `appState()` and
`observeChanges(observer)` and forwards all token/lifecycle operations from
`MainActivity` (`ChangeActor.UI`) and `ShellControlProvider`
(`ChangeActor.ADB`) to the store. `MainActivity` renders controls, badges
(`New changes: N - <Screen> count`) and recent events from the snapshot on
resume/observation/1 s poll; an adb-originated change while open posts a toast
from `announceAdbChanges`. Tapping the badge clears unread counts.

No screen split is done here; #270-#274 build the six destinations on this
store. Details in [adb-control](adb-control.md) and
[architecture](architecture.md); decision 0127.
