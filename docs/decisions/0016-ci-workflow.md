---
title: CI workflow (T1.1.4)
description: "build.yml runs doctor, ./build.sh on JDK 17, uploads phone-router-apk artifact."
status: accepted
date: 2026-12-18
tags: [ci, build]
type: decision
---

# CI workflow (T1.1.4)

`.github/workflows/build.yml` runs on push to `main` and on pull requests. It uses JDK 17 (Temurin) and the runner's preinstalled Android SDK plus `sdkmanager` for `platforms;android-35` and `build-tools;35.0.0` (same approach as termux-apkbuild's smoke workflow, because `android-actions/setup-android` fails on the runner's cmdline-tools 16), runs `bin/apkbuild doctor` and `./build.sh`, and uploads `out/phone-router.apk` as artifact `phone-router-apk` with `actions/upload-artifact@v7`.
