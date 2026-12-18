---
title: RouterService foreground service (T1.2.2)
description: "specialUse foreground service, ongoing notification with Stop action, state in core.ServiceState."
status: accepted
date: 2026-12-18
tags: [android, service]
type: decision
---

# RouterService foreground service (T1.2.2)

`RouterService` runs with manifest type `specialUse` (`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` permissions, special-use subtype property) and posts an ongoing low-importance notification on channel `phone_router_service` with a `Stop` action. Start is any non-stop intent (`ACTION_START` or a plain service start); `ACTION_STOP` removes the foreground notification and stops the service. Android-free state and notification text live in `core.ServiceState` and are tested on the JVM. `MainActivity` requests `POST_NOTIFICATIONS` on Android 13+, while the notification itself is still posted if the permission is denied. Since the service is not exported (adb shell cannot start it directly), `MainActivity` starts it with `ACTION_START` on launch; T1.2.3 adds the Start/Stop buttons.
