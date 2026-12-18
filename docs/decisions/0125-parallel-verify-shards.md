---
title: Parallel verify shards with shared compiled core classes (#280)
description: "Compile Android-free core Java once in a verify-classes job, upload it as an artifact, run deterministic verifiers in parallel matrix shards with PHONE_ROUTER_CORE_CLASSES, validate the prebuilt classes fail-closed and keep explicit live-network exclusions enforced by ci_wiring_check."
status: accepted
date: 2026-12-18
tags: [ci, performance, verification, matrix]
type: decision
---

# Parallel verify shards with shared compiled core classes (#280)

Epic 9 (#279) measured the `verify` job at 5-7 minutes because 18 deterministic
scripts ran sequentially and each one recompiled all 376 core Java files from
scratch. The workflow now separates a `verify-classes` job that runs
`./scripts/verify-compile-core.sh out/verify-classes` once (using
`compile_core_classes` from the shared `scripts/verify-java.sh` helper) and
uploads the `verify-classes` artifact from `out/verify-classes` with
`if-no-files-found: error`.

The `verify` job depends on `verify-classes` and runs a `fail-fast: false`
matrix of shards that download that artifact into `out/verify-classes` and set
`PHONE_ROUTER_CORE_CLASSES` to it. The shards are `local` (the 15 fast
deterministic scripts, the only shard with Go setup), `coverage`
(`verify-coverage.sh`), `coverage-trend` (`verify-coverage-trend.sh`) and
`rotation` (`verify-rotation.sh`). The three coverage/rotation scripts each
take roughly 106-116 seconds on their own, so they run in parallel instead of
serializing behind one another. The shard runner fails closed on an empty
`SHARD_SCRIPTS`, rejects paths outside `scripts/verify-*.sh`, requires each
script file to exist and exits nonzero with the script status when any script
fails; `timeout-minutes: 15` and every gate remain unchanged.

All verify scripts that compile Java source `scripts/verify-java.sh` and call
`load_core_classes "$work"` and `compile_verify_sources`. When
`PHONE_ROUTER_CORE_CLASSES` is set, `load_core_classes` requires an existing
directory containing `dev/mbanucu/phonerouter/core/RouterHandler.class` and
fails closed instead of silently recompiling; `compile_verify_sources` then
compiles only the fixture sources against those classes into the script's temp
work directory. When the env var is unset, local runs keep compiling core into
the temp work directory through the same helper. No verify script calls `javac`
directly.

The six live-network/external-binary exclusions (`verify-cloudflared.sh`,
`verify-supervisor.sh`, `verify-ssh-runners.sh`, `verify-tailscale-serve.sh`,
`verify-zrok.sh`, `verify-events-sse.sh`) stay listed explicitly in the
workflow comment and never run in CI. `scripts/ci_wiring_check.py` now requires
every deterministic verifier to appear exactly once in the `verify` shard
matrix, forbids excluded live scripts in active workflow lines, requires their
explicit exclusion comment, checks the `verify-classes` compile/upload,
`needs`, download and `PHONE_ROUTER_CORE_CLASSES` wiring, and rejects direct
`javac` calls in verify scripts outside the helper. `scripts/verify-ci-gates.sh`
self-tests missing/empty prebuilt class directories and broken shard,
dependency, exclusion, env and direct-javac cases.

Alternatives considered: leaving one sequential job was rejected because
repeated full-core `javac` calls dominated the runtime; letting each shard
compile its own core was rejected for the same reason; a source-hash actions
cache was rejected because cold caches race and still compile in every shard;
merging coverage and rotation into fewer shards was rejected because they are
the wall-clock long poles; skipping `verify-coverage`/`verify-coverage-trend`
because the `test` job already runs tests was rejected because those verifiers
also check coverage artifacts, gate rejection and trend workflow wiring.
