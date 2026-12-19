---
title: CI actions on audited Node24 pins (#311)
description: "Update actions/setup-go from the deprecated Node20 v5.6.0 pin to v7.1.0 and gate every workflow action pin against an audited Node24 action table."
status: accepted
date: 2026-12-19
tags: [ci, actions, node24, setup-go, fail-closed]
type: decision
---

# CI actions on audited Node24 pins (#311)

GitHub Actions runs reported `verify(local)` warning
`actions/setup-go@40f1582 targets Node20 forced Node24`. The setup-go pin
was the only workflow action still on a Node20 release; every other pinned
action already resolved to its latest release and declared `using: node24`.

## Audited pins (2026-12-19)

| Action | Release | Node runtime | Commit |
|---|---|---|---|
| `actions/checkout` | v7.0.1 | node24 | `3d3c42e5aac5ba805825da76410c181273ba90b1` |
| `actions/setup-java` | v6.3.0 | node24 | `d1374f8ac74474200d16ef8ecee22c7ae7a51880` |
| `actions/setup-go` | v7.1.0 | node24 | `d8cbb8045d7f43706b9177cceb36c1f91a6644d5` |
| `actions/cache` | v6.1.0 | node24 | `55cc8345863c7cc4c66a329aec7e433d2d1c52a9` |
| `actions/upload-artifact` | v7.0.2 | node24 | `cf430e030ddbb5b0abf93d22962f4752f3646cd9` |
| `actions/download-artifact` | v8.0.2 | node24 | `9000827ccba6bdab643e8b6fd33ac0654aef8333` |
| `dorny/paths-filter` | v4.0.3 | node24 | `ceb8a2b8f2d89434be7ff52d3de7ec3738c5cc9d` |

`actions/setup-go` v7.1.0 keeps the `go-version-file`, `cache` and
`cache-dependency-path` inputs used by both Go jobs, so the module/build
cache wiring from decision 0126 stays unchanged.

## Gate

`scripts/ci_wiring_check.py` now maps `name@sha` workflow action pins to
`AUDITED_NODE24_ACTIONS`. An unknown action or an unaudited SHA fails the
CI wiring check with an `audited Node24` error, so a future action update
must record the new release/SHA audit in the same change. Tag-pinned
actions still fail the existing 40-char SHA check. `scripts/verify-ci-gates.sh`
self-tests both the deprecated Node20 setup-go SHA and an unknown action
repository against the check.

Alternatives rejected: bumping only the workflow lines without a gate
lets the next action update silently reintroduce a deprecated runtime;
checking the runtime over the network would make the wiring check depend
on GitHub API availability instead of staying deterministic and fail-closed.
