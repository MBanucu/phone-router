# adb control surface

The app exposes a shell/root-only control surface over
`content://dev.mbanucu.phonerouter.control` so directory operations work
without touching the UI. It is a `ContentProvider` (`ShellControlProvider`)
that delegates to the Android-free `core.control.ShellControl` dispatcher and
existing `RouterService` operations.

## Security

- Manifest: the provider is `android:exported="true"`, requires
  `android.permission.DUMP`, and disallows URI grants. `RouterService` is also
  exported and requires `android.permission.DUMP` so shell can cold-start or
  re-enable it through `am start-foreground-service`; its existing actions are
  start, stop, kill and re-enable, so no extra operation is exposed.
- In-process guard: every `call` re-checks `Binder.getCallingUid()` with
  `ShellCaller.requireShellOrRoot` and allows only shell UID 2000 or root UID
  0. Apps, isolated UIDs and system UID 1000 are rejected fail-closed with a
  `SecurityException`; unsupported provider CRUD methods throw as well.
- Results are returned as string result extras (`ok`, `error`, operation
  fields). Plaintext gadget and directory tokens are returned only in the
  `token` extra of the creating/rotating command and are never logged.
- Route/domain CRUD uses the same boundary validation as the Routes and
  Settings screens (`Route.fromJson`, `RouteConflicts`,
  `ServerSettings.requiredDirectoryDomain`) and never logs full route/domain
  payloads or secrets.
- Shared state: `core.state.AppStateStore` (decision 0127) is the single source
  of truth for token/service/lifecycle snapshots, recent events and per-screen
  unread badges. The provider calls the same `RouterService` store operations
  as the UI with `ChangeActor.ADB` (UI uses `ChangeActor.UI`); adb gadget
  creates/revokes, directory-token rotation, route create/update/delete,
  domain save and start/stop write actor-tagged audit entries (`actor=adb`).
  `MainActivity` renders from the store snapshot, observes changes live, shows
  a badge (`New changes: N - Gadgets 1`) and recent-events line, and toasts
  adb-originated summaries while open, so adb-driven token create/revoke,
  start/stop, leak-rotate, kill switch, route create/update/delete/rotation,
  domain save and service changes show up without restart or manual refresh.
- Route create/update/delete reuse the shared `RouteConflicts` name and
  public-path rules and `RouterHandler`'s DAO path, record `create-route` /
  `update-route` / `delete-route` audit entries and Routes events, and persist
  through `SqliteRouteDao` (decision 0148). `set-domain` and the Settings
  domain form share `RouterService.saveDirectoryDomain` validation/normalization
  and record `set-domain`; invalid/conflicting/missing inputs fail closed with
  `ok=false` and no write.
- Route rotation records `rotate-route` audit entries and Routes events; the
  Routes screen list/detail refresh from the shared service snapshot live.
- Gadget create/revoke updates the open Gadgets list/detail live (new tile,
  revoked status, token origin `via adb`), without revealing plaintext in UI;
  agent connect/disconnect and protocol activity refresh `GadgetPresence`
  (connected state and last seen) from the 1 s tick.
- Providers and Audit refresh from the same snapshot: provider health/quota
  from the 1 s tick updates the open Providers list/detail live, and adb
  actions add actor-tagged audit rows (`actor: adb`) that appear in the open
  Audit screen without restart. `status` includes `providers` JSON (sorted by
  provider with `provider`, `active`, `health`, `lifetime`, `quota:"unknown"`,
  `quotaNotes`) and `ngrokQuota` JSON (labeled `source`, requests/bytes/limits
  and `status`) so scripts can check whether a provider is degraded without
  opening the UI.

## Commands

The Settings ADB control surface card explains the shell-uid guard and copies
these exact commands (#274). All examples use the exact provider authority and
method names. `content call`
takes the gadget name in `--arg` and the provider wire value in
`--extra provider:s:<provider>`; provider values are `phone-apps`, `termux`,
`nixos`, or `Muse`.

Status (works while stopped; returns `running`, `killSwitch` and normalized
`domain`):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method status
```

List services and gadgets (requires running service; returns JSON arrays in
`services` and `gadgets` without token hashes):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method list
```

List configured routes (requires running service; returns a sorted `routes`
JSON array of route config fields including `upstream` and `notes`, never
tokens):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method list-routes
```

Create or update a route from a complete route JSON object in the `route`
extra (requires running service; `--arg` is the route name and must match the
JSON `name`; duplicate name/public-path, unknown enum or missing field
fail closed with `ok=false` and no write):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method create-route --arg herdr --extra route:s:'{"name":"herdr","provider":"termux","protocol":"website","publicPath":"/herdr","upstream":"http://127.0.0.1:7684","auth":"gateway-login","status":"active","tunnelProvider":"pinggy","resolution":"redirect","tunnelOwner":"service","updateMode":"push-pull","handoverMode":"ack-barrier","shortcutMode":"auto","notes":"herdr via ttyd"}'
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method update-route --arg herdr --extra route:s:'{"name":"herdr","provider":"termux","protocol":"website","publicPath":"/herdr","upstream":"http://127.0.0.1:7684","auth":"gateway-login","status":"active","tunnelProvider":"pinggy","resolution":"redirect","tunnelOwner":"service","updateMode":"push-pull","handoverMode":"ack-barrier","shortcutMode":"auto","notes":"herdr via ttyd"}'
```

Delete a route by name (requires running service; unknown route is
`ok=false`):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method delete-route --arg herdr
```

Set the public directory domain (works while stopped; accepts a host or
`http(s)://` URL, normalizes to the lowercase host and persists
`directory_domain`; blank or malformed input fails closed):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method set-domain --arg t-shirt-selected-stingily.ngrok-free.dev
```

Rotate one route's endpoint now (requires running service; phone-managed
tunnels rotate immediately and agent-owned endpoints receive a `rotate-now`
order; returns `route` and `result`):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method rotate --extra route:s:herdr
```

Create a gadget token (returns plaintext `token` once in the adb result only;
`--arg` is the gadget name and `--extra provider:s:` is the provider):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method create-gadget --arg laptop-agent --extra provider:s:nixos
```

Revoke a gadget token (withdraws its endpoints and closes live sessions):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method revoke-gadget --arg laptop-agent
```

Rotate the directory token (returns plaintext `token` once in the adb result
only):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method rotate-directory-token
```

Start or stop the directory foreground service. While the app is already
running, `content call` start/stop works:

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method start
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method stop
```

Android 12+ blocks background foreground-service starts from the app process.
For a cold start (or after a force-stop) start the shell/root-guarded exported
service directly; it requires `android.permission.DUMP`:

```sh
adb shell am start-foreground-service -n dev.mbanucu.phonerouter/.RouterService -a dev.mbanucu.phonerouter.action.START
```

Leak-rotate all managed tunnels and agent-owned services (returns JSON arrays
`rotatedManaged` and `rotatedAgents`):

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method leak-rotate
```

Engage or re-enable the persisted kill switch:

```sh
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method kill-switch-on
adb shell content call --uri content://dev.mbanucu.phonerouter.control --method kill-switch-off
```

After the kill switch has stopped the service and the app is cold, re-enable
and start it through the same guarded exported service:

```sh
adb shell am start-foreground-service -n dev.mbanucu.phonerouter/.RouterService -a dev.mbanucu.phonerouter.action.REENABLE
```

`start` fails with `ok=false` while the kill switch is engaged; use
`kill-switch-off` (or the `am start-foreground-service` re-enable command)
to clear the flag and start the directory. From a cold process `start` and
`kill-switch-off` return `ok=false` telling you to use
`am start-foreground-service` rather than crashing. Operations that need the
shared running directory (`list`, `list-routes`, `create-route`,
`update-route`, `delete-route`, `create-gadget`, `revoke-gadget`,
`rotate-directory-token`, `rotate`, `leak-rotate`) return an error when the
service is stopped. Every reply contains `ok=true` or `ok=false` plus `error` on failure.

## Results

- `status`: `running=true|false`, `killSwitch=true|false`, `domain` (normalized
  host or empty), `providers` JSON
  array (provider/active/health/lifetime/quota/quotaNotes), `ngrokQuota` JSON
  object (source/requests/requestLimit/bytes/byteLimit/status)
- `list`: `services` JSON array, `gadgets` JSON array of
  `{"name","provider","tokenActive"}`
- `list-routes`: `routes` JSON array of route config fields sorted by name
  (includes `upstream` and `notes`)
- `create-route` / `update-route`: `name`, `route` JSON config
- `delete-route`: `name`
- `set-domain`: `domain` (normalized host)
- `rotate`: `route`, `result` (`Rotated endpoint for <name>` or
  `Ordered rotate-now for <name>`)
- `create-gadget`: `gadgetName`, `provider`, `token` (plaintext once)
- `revoke-gadget`: `gadgetName` (unknown gadget is `ok=false`)
- `rotate-directory-token`: `token` (plaintext once)
- `start` / `stop`: `started=true` / `stopped=true`
- `leak-rotate`: `rotatedManaged` JSON array, `rotatedAgents` JSON array
- `kill-switch-on` / `kill-switch-off`: `killSwitch=true` / `killSwitch=false`

Tests: `ShellControlTest` covers shell/root authorization and every operation
with a fake port plus no-secret output (including route create/update/delete
validation, domain normalization/rejection and `status.domain`);
`AppStateStoreTest` covers adb create
while UI is open (badge, recent event, no reveal, `actor=adb` audit),
revoke/rotate/lifecycle/route-CRUD/domain/route-rotation and observer isolation;
`RouterHandlerTest` covers production route CRUD persistence/conflicts;
`TokenManagementViewModelTest` covers shared gadget state for adb/UI
create/revoke plus masked token ids and creation origins;
`GadgetsScreenWiringTest` covers the Gadgets list/detail/create/reveal
wiring and live presence refresh; `ProvidersScreenWiringTest` covers the
Providers/Audit live refresh, actor tags and status provider/ngrok parity;
`AdbControlWiringTest` checks the manifest provider guard, provider UID check
before dispatch, RouterService/MainActivity store and observer wiring plus
these quoted commands. Decisions 0124, 0127, 0132, 0134, 0136, 0148.
