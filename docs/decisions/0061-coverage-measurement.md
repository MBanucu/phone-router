---
title: Coverage measurement in test.sh and CI (#165)
description: "test.sh runs JVM tests with the pinned JaCoCo agent and writes a report plus Markdown summary under out/coverage; CI publishes the summary and uploads the report, with no coverage gate."
status: accepted
date: 2026-12-18
tags: [coverage, ci, testing]
type: decision
---

# Coverage measurement in test.sh and CI (#165)

`test.sh` pins JaCoCo 0.8.16 (agent runtime jar and CLI nodeps jar), caches both in `$XDG_CACHE_HOME/phone-router` (default `~/.cache/phone-router`) and checks their SHA-256 hashes before each run, like `./format.sh`. Core and test classes compile to separate output directories so the report measures only `core/` sources. Each test class runs with `-javaagent` writing `out/coverage/jacoco.exec`; the CLI writes HTML, XML and CSV reports into `out/coverage/`, and `scripts/coverage_summary.py` prints the Markdown summary to stdout and `out/coverage/summary.md`.

Coverage is report-only: there is no threshold gate and the test exit code is unchanged. CI writes the summary into the job step summary and uploads `out/coverage/` as the `coverage-report` artifact. `scripts/verify-coverage.sh` runs `./test.sh` and checks that the report and summary files exist.

Alternatives: adding JaCoCo to the app runtime or build (rejected: zero external dependencies and plain `javac`/`java` stay intact); a coverage threshold gate (rejected for now: the issue asks only for visibility); Gradle or Maven (rejected: the repo has no Gradle or Maven).
