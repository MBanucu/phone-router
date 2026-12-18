---
title: Shared app state store and change notifications (#269)
description: "Android-free AppStateStore holds the single shared snapshot (running/kill switch, services, quota, tokens, recent events, unread badges) and publishes structured AppChange notifications so MainActivity and adb control call the same actor-tagged operations, with badge/toast/recent-events updates and adb-tagged audit entries."
status: accepted
date: 2026-12-18
tags: [ui, state, adb, audit, sync]
type: decision
---

# Shared app state store and change notifications (#269)

Epic 8 makes the app six focused screens (#270-#274), and #266 introduced shell-only
adb control plus live UI sync. Before #269, shared state lived in several places:
`RouterService` static snapshots, `TokenManagementViewModel`'s own `ChangeHub`,
`MainActivity` polling, and adb actions had no shared actor-tagged change event
or badge. #269 moves the shared state into one Android-free `core.state.AppStateStore`
used as the single source of truth by UI screens and adb callers.

`AppStateSnapshot` carries running/kill-switch state, the service list snapshot,
provider quota snapshot, token management view, gadget summaries, bounded recent
changes, per-screen unread badge counts and the change sequence. `AppChange`
records sequence, timestamp, `ChangeActor` (`ui`, `adb`, `system`), destination
`AppScreen` (`Status`, `Routes`, `Gadgets`, `Providers`, `Audit`, `Settings`),
action and a secret-free summary. `AppStateStore` mutates through actor-tagged
operations (`createGadgetToken`, `revokeGadget`, `rotateDirectoryToken`,
`directoryStarted`/`directoryStopped`/`killSwitchEngaged`/`directoryReenabled`,
`recordLeakRotation`) and state-update methods (`updateServices`, `updateQuota`,
`refreshTokens`, `dismissRevealedGadgetToken`, `attachTokens`/`detachTokens`).
Observers receive immutable snapshots after state locks are released; a failing
observer is logged and never blocks others. The store does not perform I/O under
its state lock.

UI and adb are equal callers: `MainActivity` calls `RouterService` with
`ChangeActor.UI`, `ShellControlProvider` calls the same methods with
`ChangeActor.ADB`, and `RouterService` owns one process-wide `AppStateStore`
whose audit sink writes to `SqliteAuditDao`. Only in-app UI creation reveals a
gadget plaintext in shared view state; adb creation returns plaintext only in
its result extras. Gadget issue/revoke and directory-token rotation record
actor-tagged audit entries (`CREATE_GADGET`, `REVOKE`, `ROTATE_DIRECTORY_TOKEN`,
plus `START`/`STOP` for lifecycle actions), so adb actions appear with
`actor=adb` in the Audit screen while UI actions appear with `actor=ui`.
`MainActivity` renders status, service list, quota, tokens, badge text
(`New changes: N - Gadgets 1`) and recent events from the store snapshot; a new
adb change while the activity is open raises a toast via `announceAdbChanges`
and the badge clears on tap (`markChangesSeen`/`markScreenSeen`). The existing
1 s refresh remains for countdowns/route/audit panels until the screen split.

Alternatives considered: keeping per-view-model `ChangeHub`s (rejected:
scattered state and no actor/destination/badge semantics), making the store an
Android `ViewModel`/LiveData (rejected: plain Java zero-dep, core must remain
Android-free), and encoding adb actor only in the provider (rejected: UI and
adb must share one mutation path and one audit trail). #270-#274 consume this
store for navigation screens; no screen split is done here. Tests:
`AppStateStoreTest` (adb create while UI open: badge, recent event, no reveal,
actor=adb audit; UI reveal; revoke/rotate/lifecycle; observer isolation),
`TokenManagementViewModelTest`, `GadgetTokensTest`, `AuditActionTest`, and
updated wiring tests. Decision 0127.
