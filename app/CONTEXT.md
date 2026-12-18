# app — Android shell and Android-free core

One job: the Android app and its in-repo directory server: Android adapters,
UI, SQLite binding, and the zero-dependency Java 17 core.

## Inputs
- Reference (every run): `../docs/wiki/architecture.md`,
  `../docs/BRIEF.md`, `../docs/CLEAN_CODE.md`, `../docs/decisions/`.
- Sources: `src/dev/mbanucu/phonerouter/` (Android adapters and UI),
  `src/dev/mbanucu/phonerouter/core/` (Android-free server/core),
  `src/dev/mbanucu/phonerouter/db/` (SQLite adapters), `res/`,
  `AndroidManifest.xml`.
- Build inputs: `../build.sh`, vendored `../bin/apkbuild` and
  `../lib/apkbuild.sh`.

## Process
- Stack: plain Java 17, zero external dependencies, no Gradle/Kotlin; minSdk
  26 / targetSdk 35; Android built-in `org.json` and SQLite.
- Keep logic Android-free under `core/` (HTTP/WS/SSE server, JSON, SQLite DAO
  ports, registry, auth, events, agent, handover, tunnel, shortcuts, health,
  alert, control-plane, UI view models). Put Android adapters (service,
  activity, boot receiver, notifications, `NsdManager`, SQLite) outside
  `core/`.
- `RouterService` owns the server, 1 s tick, rotation/supervision and
  SharedPreferences settings; `MainActivity`/panels are thin UI over view
  models.
- Release APK is not debuggable; `./build.sh debug` generates a debuggable
  manifest for `adb run-as` and builds `../out/phone-router-debug.apk`.

## Outputs
- `../out/phone-router.apk` (release, `./build.sh`) and
  `../out/phone-router-debug.apk` (`./build.sh debug`).
- Compiled classes; runtime registry database `registry.db` (schema v7).

## Check
Run from repo root: `python3 scripts/architecture_check.py` (core must not
reference `android.*`/`androidx.*`), `./format.sh --check`, `./test.sh`
(JVM tests + coverage gate), `python3 scripts/test_presence.py <base> <head>`
(app/src changes need a substantive same-package `*Test.java` change), and
`./build.sh` / `scripts/verify-release-variant.sh`.
