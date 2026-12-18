---
title: Release and debug APK variants (#164)
description: "Default ./build.sh builds a non-debuggable release APK; ./build.sh debug generates a debuggable manifest and out/phone-router-debug.apk for adb run-as."
status: accepted
date: 2026-12-18
tags: [android, build]
type: decision
---

# Release and debug APK variants (#164)

`app/AndroidManifest.xml` no longer sets `android:debuggable`, so the release APK built by `./build.sh` (the default, also `./build.sh release`) writes `out/phone-router.apk` with no debuggable flag; Android treats an absent flag as false. `./build.sh debug` writes a generated `out/AndroidManifest-debug.xml` with `android:debuggable="true"` and builds `out/phone-router-debug.apk`, keeping the debuggable dev APK that `adb run-as` needs. `install.sh` takes the same `release|debug` variant (default release) and installs the matching APK. `scripts/verify-release-variant.sh` builds both variants and checks `aapt dump xmltree` and `aapt dump badging`: release has no debuggable flag and badging has no `application-debuggable`; debug has the flag true. CI builds the release APK and fails if its manifest or badging reports debuggable.

This refines decision [0024-bind-address-setting.md](0024-bind-address-setting.md): the debug APK stays debuggable on opt-in, while the release path is no longer debuggable.

Alternatives: a manifest placeholder was rejected because `aapt2 link` has no manifest-merger placeholder support and the vendored apkbuild passes one manifest straight through; a second full debug manifest was rejected because the two copies would drift. The build-variant argument was chosen as the smallest change.
