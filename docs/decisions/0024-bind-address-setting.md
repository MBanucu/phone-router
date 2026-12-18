---
title: Bind-address setting (T1.2.6)
description: "bind_mode prefs: loopback default (127.0.0.1), lan/hotspot bind 0.0.0.0; debug APK debuggable for run-as."
status: accepted
date: 2026-12-18
tags: [android, networking]
type: decision
---

# Bind-address setting (T1.2.6)

`core.ServerSettings` parses the stored string `bind_mode` in the `settings` SharedPreferences (`loopback` default, `lan`, `hotspot`; null or invalid values fall back to `loopback`). `loopback` binds `127.0.0.1`; `lan` and `hotspot` bind `0.0.0.0` for now, with interface-specific binding deferred to Epic 4. `RouterService` reads the mode when it starts the HTTP server, so a restart applies a changed setting. The debug APK manifest sets `android:debuggable="true"` so `adb run-as` can set the preference for on-device verification; remove it for release builds.
