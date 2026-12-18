---
title: Leak-rotation one-tap and persisted kill switch (#105)
description: "One-tap leak rotation rotates every managed tunnel immediately and orders agent rotate-now commands; the kill switch stops tunnels, signals agents to tear down, stops directory listeners and persists a flag that blocks boot and explicit starts until re-enabled, with audit and alert events."
status: accepted
date: 2026-12-18
tags: [epic6, lifecycle, security, alerts, ui]
type: decision
---

# Leak-rotation one-tap and persisted kill switch (#105)

`core.LeakRotation` orchestrates one-tap leak response with two targets:
managed tunnels (`TunnelRotationLoop.rotateAllOnLeak`, which rotates every
active phone-managed service with a `LEAK` handover so old endpoints retire
immediately without waiting for subscriber ACKs and one failure does not
block the others) and agent-owned endpoints (`AgentService.rotateAll`, which
orders `rotate-now` to every non-phone endpoint owner). Each affected service
is audited as `rotate-all` with reason `leak-suspected`, and a critical
`leak` alert (`directory`, `leak-rotate-all`) is raised through the existing
`AlertService`; managed leak handovers also keep their per-service
`handover-leak` alerts.

`core.KillSwitch` owns the persisted engaged flag through a `Store` port and
fails closed: `engage()` persists `true` before any side effect, then stops
all phone-managed tunnels and withdraws their endpoints, orders `teardown` to
every agent-owned endpoint and withdraws those endpoints
(`AgentService.teardownAll`), and invokes the directory-listener stop hook.
A side-effect failure still runs the remaining operations and records audit
and alert events before rethrowing. `engage()` is idempotent when already
engaged, audits `kill-switch` per stopped/signalled service (or `directory`
when none), and raises a critical `leak` alert (`directory`,
`kill-switch-engaged`). `reenable()` clears the persisted flag only when it
was engaged, audits `reenable` (`directory`, `user-reenabled`) and raises an
info `rotation` alert (`kill-switch-reenabled`). `KillSwitch.shouldRestartOnBoot`
allows `BOOT_COMPLETED` restart only when `BootRestart` says the service was
left running and the kill flag is false.

Production wiring: `RouterHandler` builds `LeakRotation` and exposes
`rotateAllOnLeak(now)` plus `killSwitch(store, stopDirectoryListeners)` wired
to the supervisor, agent service, shared audit log and alert dispatcher;
`RouterService` publishes the handler for the UI rotate-all call, handles
`ACTION_KILL` (engage, persist running false, stop HTTP/LAN/mDNS/forwarder
listeners and foreground service) and `ACTION_REENABLE` (start normally then
clear the persisted flag), and refuses ordinary/sticky starts while engaged.
`KillSwitchStore` stores `kill_switch_engaged` in the existing settings
SharedPreferences with synchronous fail-closed commit; `BootReceiver` checks
`KillSwitch.shouldRestartOnBoot`. `MainActivity` adds a confirmed rotate-all
button, a confirmed kill-switch button and a re-enable button; kill/rotate
require explicit `AlertDialog` confirmation and the directory is only
restarted after re-enable.

Tests: `LeakRotationTest`, `KillSwitchTest`, `EmergencyAgentOrdersTest`,
`TunnelRotationLoopTest` (leak rotate-all immediate retirement),
`AuditActionTest`, `EmergencyControlsWiringTest` (RouterHandler path through
agents, audit, alerts, listeners and re-enable) and `KillSwitchWiringTest`
(service/boot/store/UI/strings wiring). APK build verifies compilation.

Alternatives: leaving old tunnels in the normal ACK-barrier rotation during
a suspected leak (rejected: the old endpoint may stay resolvable until the
barrier/deadline); only stopping tunnels without teardown commands (rejected:
agent-owned tunnels live on other gadgets and would keep serving); storing
the kill flag only in memory (rejected: process death or boot would restart
the directory and tunnels); allowing `ACTION_START` to silently clear the
kill flag (rejected: re-enable must be an explicit separate action); firing
alerts synchronously (rejected: keeps the existing bounded async alert
dispatch so a slow channel cannot block emergency shutdown).
