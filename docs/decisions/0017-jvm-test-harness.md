---
title: JVM test harness (T1.1.5)
description: "Plain javac/java under test/ with no dependencies, main + assertions, run by test.sh in CI."
status: accepted
date: 2026-12-18
tags: [testing, build]
type: decision
---

# JVM test harness (T1.1.5)

Android-free core classes live under `app/src/dev/mbanucu/phonerouter/core/`; Android-dependent classes such as `MainActivity` stay outside that package. Tests live under `test/` in the same Android-free package and use plain `javac`/`java` with no JUnit or external dependency; each `*Test.java` has a `main` that throws `AssertionError` on failure. `test.sh` compiles core sources and tests with `--release 17`, runs each test class, and exits non-zero on failure. CI runs `./test.sh` in a `test` job in `.github/workflows/build.yml`.
