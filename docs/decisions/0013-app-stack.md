---
title: App stack
description: "Plain Java 17, zero external dependencies, Gradle-free via vendored termux-apkbuild."
status: accepted
date: 2026-12-18
tags: [stack, build]
type: decision
---

# App stack

**Decided 2026-12-18 from phone probe** (Blackview XPLORE 2, Android 15/SDK 35, arm64, 8 cores, ~16 GB RAM, 753 GB free; Termux 0.118.3, OpenJDK 21, Gradle 9.9.2 present but unused, Go 1.27, cloudflared 2026.12.0, SDK at `~/android-sdk`, adb to self at 127.0.0.1:5555; no kotlinc/bore/ngrok): **plain Java 17, zero external dependencies, Gradle-free build via MBanucu/termux-apkbuild vendored into the repo** (`bin/apkbuild-vendor`), same build script on phone and in CI. Foreground service (`specialUse`), in-repo HTTP/1.1 + WebSocket (RFC 6455) + SSE server written as small testable pieces, `org.json` and SQLite from Android itself. Core logic in Android-free packages so unit tests run on a plain JVM (Termux + CI) without an emulator. Rationale: the apkbuild path already works offline on this phone; Kotlin/AGP would add download-and-version friction for no gain at this size, and Java is more predictable for the DeepSeek implementer in small tasks.
