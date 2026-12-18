---
title: Install script (T1.1.6)
description: "install.sh builds, adb installs, starts MainActivity, checks pid; defaults to 127.0.0.1:5555."
status: accepted
date: 2026-12-18
tags: [tooling, build]
type: decision
---

# Install script (T1.1.6)

`install.sh` runs `./build.sh`, installs `out/phone-router.apk` with `adb -s "$device" install -r`, starts `dev.mbanucu.phonerouter/.MainActivity` with `am start`, and checks `pidof dev.mbanucu.phonerouter`. The device defaults to `127.0.0.1:5555` (the phone's wireless adb endpoint) and can be overridden with `ANDROID_SERIAL`.
