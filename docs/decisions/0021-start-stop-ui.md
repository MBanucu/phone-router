---
title: Start/Stop UI (T1.2.3)
description: "MainActivity shows status and Start/Stop buttons driven by ServiceState; edge-to-edge insets handled."
status: accepted
date: 2026-12-18
tags: [android, ui]
type: decision
---

# Start/Stop UI (T1.2.3)

`MainActivity` shows the service status text and Start/Stop buttons driven by `ServiceState.startEnabled()` and `stopEnabled()`. `RouterService` keeps one process-wide `ServiceState` and exposes `isRunning()`; the activity refreshes on `onResume()` and shortly after each button action. It keeps the automatic service start on launch. Start sends `ACTION_START` via `startForegroundService`, Stop sends `ACTION_STOP` via `startService`. A no-action-bar theme plus system-bar insets keep the controls above system UI under targetSdk 35 edge-to-edge.
