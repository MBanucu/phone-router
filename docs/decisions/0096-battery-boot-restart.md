---
title: Battery-exemption status/request and boot restart for RouterService (#103)
description: "Persist whether RouterService was left running so a BOOT_COMPLETED receiver restarts it only after an explicit start, expose battery-optimization exemption status with a request intent in the UI, and keep manifest permissions to the two required normal permissions."
status: accepted
date: 2026-12-18
tags: [android, lifecycle, ui, manifest]
type: decision
---

# Battery-exemption status/request and boot restart for RouterService (#103)

`core.BootRestart` is the Android-free restart-on-boot flag. Its `Store`
port exposes `wasRunning()` and `persistRunning(boolean)`; `recordStarted()`
persists true, `recordStopped()` persists false and `shouldRestartOnBoot()`
reads the flag fail-closed as false on a fresh install. `ServerSettings`
owns the preference key `service_was_running` in the existing `settings`
SharedPreferences, and the thin `BootRestartStore` adapter commits writes
synchronously (an unsuccessful commit throws instead of pretending the flag
saved).

Production wiring: `RouterService` owns a `BootRestart` created in
`onCreate`, records started after the HTTP server starts successfully and
records stopped in `stopRouter` (the explicit Stop action, notification Stop,
or startup failure). `onDestroy` does not clear the flag, so a system kill or
process death still restarts the service after boot, while an explicit user
stop persists false. `BootReceiver` listens only for `BOOT_COMPLETED`, reads
the persisted flag and, only when true, calls
`context.startForegroundService` with `ServiceState.ACTION_START`; failures
are logged instead of crashing the receiver. The manifest adds only the two
normal permissions this needs, `RECEIVE_BOOT_COMPLETED` and
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, and declares `BootReceiver`
`android:exported="false"` so only protected system broadcasts reach it.

`core.BatteryExemptionStatus` is the Android-free status enum: `EXEMPT`
for `isIgnoringBatteryOptimizations == true` (status text
`Battery optimization: exempt`, `requiresRequest()` false) and `OPTIMIZED`
otherwise (`Battery optimization: not exempt`, request needed).
`MainActivity` checks `PowerManager.isIgnoringBatteryOptimizations` on each
existing refresh, renders the status in a TextView, disables the request
button when exempt and otherwise launches
`Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` with the
`package:<packageName>` data URI. If that intent has no handler it falls
back to `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` and shows a
message when neither is available.

Tests: `BootRestartTest` covers fresh-install false, persisted true across
reload, cleared flag after stop and null-store rejection;
`BatteryExemptionStatusTest` covers both status mappings/text/request flags;
`BatteryBootWiringTest` checks the manifest entries/permissions, receiver
action and flag gate, RouterService start/stop persistence, MainActivity
battery status/request intent and strings. APK build plus `aapt dump
xmltree` verifies the compiled permissions, `BOOT_COMPLETED` receiver,
`exported=false` and `specialUse` service.

Alternatives: always starting RouterService on boot regardless of prior
state (rejected: an explicit user Stop would be silently undone); requesting
battery exemption only through the general settings list without declaring
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (rejected: the direct
`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` system dialog is the requested
minimal path and this is the only extra permission it needs); clearing the
boot flag in `onDestroy` (rejected: it cannot distinguish explicit stop from
system/process death, so boot restart would stop working after a kill);
declaring the receiver `exported="true"` (rejected: `false` still receives
the protected system broadcast while exposing nothing to other apps).
