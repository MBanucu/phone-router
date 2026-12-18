---
title: CI tool jar and Go build caches (#281)
description: "Cache pinned JaCoCo and google-java-format jars by runner OS, version and sha256 with immutable actions/cache keys, enable setup-go module/build caching, and skip setup-java and Android SDK caches because the project has no build-tool dependency manager and the runner image already ships the SDK components."
status: accepted
date: 2026-12-18
tags: [ci, cache, performance, go, java, workflows]
type: decision
---

# CI tool jar and Go build caches (#281)

History: originally recorded as decision `0125`; renumbered to `0126` after [#286](https://github.com/MBanucu/phone-router/pull/286) merged `0125-parallel-verify-shards.md` (unique-number rule under #252); wiki references updated.

CI jobs previously re-downloaded the pinned JaCoCo and google-java-format jars on every run and `setup-go` explicitly disabled its module/build cache (`cache: false`). The `build.yml` `test` and `verify` jobs now restore and save `~/.cache/phone-router` with `actions/cache` (pinned to a 40-char commit SHA) under key
`phone-router-jacoco-${{ runner.os }}-0.8.16-<agent sha256>-<cli sha256>`, and the `quality.yml` `format` job caches the same directory under
`phone-router-format-${{ runner.os }}-2.0.0-<format sha256>`. `test.sh` and `format.sh` still verify every cached jar's SHA-256 before use; a mismatch fails the job. The cache keys use separate tool-specific names because GitHub cache entries are immutable: sharing one key between jobs that populate different jar sets would let the first job save an incomplete archive and starve the other job. No `restore-keys` are configured because a stale jar restored under a fallback key would make the scripts fail their checksum check instead of downloading the correct jar.

`scripts/ci_wiring_check.py` parses the version and SHA-256 pins from `test.sh` and `format.sh` and fails when any required job lacks the `actions/cache` step, the `~/.cache/phone-router` path, a key containing the current version and every hash, or when `setup-go` does not set `cache: true` and `cache-dependency-path: agent/go.sum` in `build.yml` `verify` and `quality.yml` `agent`. `scripts/verify-ci-gates.sh` self-tests missing cache steps, stale version keys, `cache: false` and a wrong Go cache dependency path with bad fixtures.

`setup-go` cache is enabled (`cache: true`) in both Go jobs with `cache-dependency-path: agent/go.sum` so it keys the module and build caches from the module's `agent/go.sum` rather than failing at the repo root where no `go.sum` exists. `setup-java` caching is not configured because `setup-java` only caches Maven, Gradle or SBT dependency directories and this project builds with plain `javac`/`java` plus manually fetched jars, so there is no dependency-manager cache to enable. The Android SDK is not cached: the `ubuntu-26.04` hosted image already includes `platforms/android-35` and `build-tools/35.0.0`, making the existing setup step a sub-second no-op, while caching the full SDK would add a large restore and risk stale tooling; the `sdkmanager` fallback remains for an image without those components.

Alternatives rejected: deriving the cache key from `hashFiles('test.sh', 'format.sh')` (hides the actual version+sha pin and invalidates on unrelated script edits), a single shared jar cache key (partial immutable entry saved by the first job), `restore-keys` fallback (stale jar fails the fail-closed checksum check), `setup-java` `cache: maven` (no `pom.xml`/dependency manager, action errors on unresolved paths) and caching the Android SDK (slower and riskier than the image's existing installation).
