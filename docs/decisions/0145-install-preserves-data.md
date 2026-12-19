---
title: Data-preserving install with same signing, backup and fail-closed checks (#312)
description: "install.sh verifies the installed signer matches the new APK, refuses downgrades and backup failures, backs up app data first, warns on release/debug switches, installs with -r --no-incremental and verifies firstInstallTime is unchanged; build.sh keeps both variants on one persistent keystore."
status: accepted
date: 2026-12-19
tags: [tooling, build, signing, data-loss, fail-closed]
type: decision
---

# Data-preserving install with same signing, backup and fail-closed checks (#312)

A debug install over the phone's existing app wiped the directory domain,
routes and ngrok PAT. `install.sh [release|debug]` now refuses to trade app
data for a successful install and keeps release and debug on the same signing
identity. This supersedes the install commands in decision
[0018-install-script.md](0018-install-script.md) and keeps the variant split
of decision [0058-release-variant.md](0058-release-variant.md).

## Behavior

- `build.sh` keeps both variants on one persistent signing identity: when
  `KEYSTORE` is unset and `$HOME/.android/debug.keystore` does not exist yet,
  it leaves `KEYSTORE` unset so apkbuild lazily creates that default key;
  once the file exists it pins that same path, and it exports the existing
  default store password, alias and key password if unset. A local release
  and debug APK therefore carry the same certificate without breaking a
  fresh CI checkout where no debug keystore exists yet.
- `install.sh` checks that the adb device is in `device` state, builds the
  requested variant, and never calls `adb uninstall` or `pm clear`.
- When the package is already installed, `install.sh` reads `pm path`,
  `dumpsys package` (`versionCode`, `pkgFlags`, `firstInstallTime`), pulls the
  installed APK and compares its SHA-256 signer certificate digests from
  `apksigner verify --print-certs` with the new APK. A different signing key
  fails before install with the warning that uninstalling to change keys
  would wipe domain/routes/tokens. An APK `versionCode` lower than the
  installed one fails before install; downgrade is refused rather than forced.
  Switching release <-> debug prints a warning after the same-signing check
  and continues because data is preserved.
- Before replacing an installed package it stops the app and writes a backup
  to `out/backups/<package>-<variant>-<UTC stamp>-<pid>` (directory 0700,
  mktemp file 0600, ignored by git, may contain secrets). Debuggable installs
  use `adb exec-out run-as <package> tar -cf - .` validated with `tar -tf`;
  non-debuggable release installs fall back to `adb backup -f <file> -noapk
  <package>` (the phone must unlock/confirm the prompt) and require a
  non-empty file whose first line is `ANDROID BACKUP`. A failed, canceled or
  empty backup aborts before install (data-loss risk). A fresh install with
  no existing package skips backup and signature/downgrade preflight.
- Installation uses `adb install -r --no-incremental` (no incremental
  install, no downgrade flag, no uninstall). After an update `install.sh`
  re-reads `firstInstallTime` and fails naming the backup path if it changed,
  because a changed value means Android treated the package as a fresh
  install and app data may have been wiped. It then starts `MainActivity` and
  checks `pidof`.
- `scripts/verify-ci-gates.sh` (`check_install_script`) drives `install.sh`
  with fake `adb`, `apksigner`, `aapt` and `build.sh`, covering fresh install,
  debug run-as tar backup, release adb-backup fallback, variant-switch
  warning, signing mismatch failure, downgrade failure, failed/empty backup
  failure, post-install wipe detection, backup-before-install ordering, absence
  of `uninstall`/`clear`, and the shared keystore pin in `build.sh`.

## Alternatives

- Uninstalling or clearing data before install was rejected: it is the data
  loss this issue fixes. Switching signing keys is refused with an actionable
  error instead.
- Using only `adb install -r` was rejected: it gives no backup and silently
  relies on matching installers, so a different-key APK or a wrong variant
  could lead to a manual uninstall and wipe.
- Malformed or missing preflight data fails closed instead of skipping the
  checks; a backup failure is treated as a data-loss risk and stops install.
- Using only `adb backup` was rejected as the first choice because its
  on-device confirmation blocks non-interactive debug installs; the debug
  run-as archive is non-interactive and `adb backup` remains the release
  fallback. Adding an in-app backup provider was rejected as a larger secret
  exposure surface for an install-script fix.
