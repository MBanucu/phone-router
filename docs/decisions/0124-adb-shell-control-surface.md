---
title: Shell-only adb control surface (#266)
description: "An exported ContentProvider guarded by android.permission.DUMP plus a Binder.getCallingUid shell/root check exposes status, token, service list, start/stop, leak-rotate and kill-switch operations through environment-free core dispatcher logic that reuses RouterService, with observable shared state keeping an open UI in sync and plaintext tokens only in adb result extras."
status: accepted
date: 2026-12-18
tags: [adb, shell, control, security, ui, tokens]
type: decision
---

# Shell-only adb control surface (#266)

Michael asked for app functionality to be usable from adb without touching the UI; creating a
gadget token during #108 previously required `uiautomator` UI automation. The app now declares an
exported `ShellControlProvider` (`content://dev.mbanucu.phonerouter.control`) requiring
`android.permission.DUMP` in the manifest and re-checking `Binder.getCallingUid()` on every call
through Android-free `core.control.ShellCaller`: only shell UID 2000 or root UID 0 is accepted,
and app/system/isolated UIDs fail closed with `SecurityException`. Unsupported provider CRUD
methods also fail closed.

`core.control.ShellControl` is the Android-free operation dispatcher (status, list,
create-gadget, revoke-gadget, rotate-directory-token, start, stop, leak-rotate, kill-switch-on,
kill-switch-off) with string result extras (`ok`, `error`, operation fields). The provider is a
thin adapter whose `Operations` port calls existing `RouterService` static operations and shared
`TokenManagementViewModel`/`ServiceListSnapshot` state, so token issuance/revocation, endpoint
withdrawal, revocation hooks, leak retirement, audit/alert recording and persisted kill-switch
side effects are not duplicated. Gadget creation from adb uses a no-reveal issue path: plaintext
tokens are returned only in the adb `token` extra and never assigned to shared UI reveal state or
logged; directory rotation uses the existing `DirectoryTokenProvisioner`.

Shared observable state is a `core.ChangeHub`: `TokenManagementViewModel` notifies on gadget,
directory-token and list changes, `RouterService` forwards those plus lifecycle, service-list and
quota snapshot changes through `observeChanges`, and `MainActivity` refreshes on resume, keeps its
1 s poll, and subscribes/unsubscribes its observer in `onResume`/`onPause` (posting callbacks to
the UI thread). Thus an adb token create/revoke, start/stop, leak/kill or service change appears
in an open or later-opened UI without restart or manual refresh. `RouterService.start/stop/kill/
reenable` centralize the service intents used by both the activity and the provider.

Android 12+ blocks background foreground-service starts from the app process, so `RouterService`
is also exported with `android.permission.DUMP` (same shell-only guard, no extra operations):
cold start and cold kill-switch re-enable go through `adb shell am start-foreground-service` with
the existing `START`/`REENABLE` actions, while `content call start`/`kill-switch-off` work while
the app is already running and return a clear `ok=false` hint instead of crashing when cold.

Exact `adb shell content call` and `am start-foreground-service` commands, provider wire values and result extras are documented in
[the wiki adb-control page](../../docs/wiki/adb-control.md). Alternatives considered:
`BroadcastReceiver` with `getSentFromUid` (rejected: only API 34+; `Binder.getCallingUid` on a
provider is universal and reliable for `content call`) and granting only a manifest permission
(rejected: an in-process UID guard is an explicit fail-closed second check). Tests:
`ShellControlTest`, `TokenManagementViewModelTest` (adb create while UI state open) and
`AdbControlWiringTest` (manifest guard, UID-before-dispatch, shared observability, quoted wiki
commands).
