---
title: Skeleton vendoring (T1.1.2)
description: "termux-apkbuild v1.2.1 vendored verbatim into the repo; build.sh writes out/phone-router.apk."
status: accepted
date: 2026-12-18
tags: [build, vendoring]
type: decision
---

# Skeleton vendoring (T1.1.2)

The local `~/projects/termux-apkbuild` working tree was one commit behind its remote and did not have `bin/apkbuild-vendor`; it was taken from tag `v1.2.1` (`origin/main`) and run with the repo root as target, so this repo carries `bin/apkbuild`, `lib/apkbuild.sh`, `VERSION` and `SHA256SUMS` verbatim. `build.sh` calls `bin/apkbuild apk` and writes `out/phone-router.apk` (`out/` is ignored). A minimal `MainActivity` and `strings.xml` are included in the skeleton so the one APK build proves the full pipeline; T1.1.3 can verify and close the existing activity.
