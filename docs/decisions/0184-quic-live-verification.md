---
title: "Live verification of QUIC data plane with demo.dir (#413)"
description: "Add a deterministic loopback live verifier for the QUIC publisher listener with demo.dir: generate a local certificate, start the publisher, connect a QUIC v1/TLS 1.3 client with ALPN phone-router-quic/1, prove PRQ1 PROBE and DATA relay, and fail closed on unknown service names. No real phone, tunnel or directory is touched."
status: accepted
date: 2026-12-20
tags: [quic, live-verification, demo.dir, publisher, epic-14]
type: decision
---

# Live verification of QUIC data plane with demo.dir (#413)

Epic 14 (#405) makes QUIC the preferred data plane. #407 adds the Go
dependency and stream primitives, #408 adds the publisher-side QUIC listener,
and #412 adds config and NixOS options. This task adds the deterministic
live verification for the publisher QUIC listener using the `demo.dir`
service name from the QUIC tests and use case 7.

## Decision

- Add deterministic live verifier `scripts/verify-quic-live.sh` that builds
  the Go agent, runs a Go live test exercising the publisher QUIC listener
  with `demo.dir`, and prints `PASS verify-quic-live`.
- Add Go test `TestQuicLiveVerifyDemoDir` in `agent/quicpublisher` that
  generates a self-signed certificate for `demo.dir`, starts the publisher
  on a loopback UDP address, connects a QUIC v1/TLS 1.3 client with SNI
  `demo.dir` and ALPN `phone-router-quic/1`, sends a `PRQ1` PROBE stream
  and asserts status `0x00`, sends a `PRQ1` DATA stream with `hello` and
  asserts the origin echo `echo:hello`, and asserts an unknown service name
  fails closed.
- Wire `scripts/verify-quic-live.sh` into the CI `verify (local)` shard and
  `scripts/ci_wiring_check.py` as a deterministic verifier.
- Update `docs/wiki/quic-data-plane.md`, `docs/wiki/state.md`,
  `docs/wiki/architecture.md` (scripts contract) and the `agent/` and
  `scripts/` CONTEXT.md files.
- No production behavior, live phone setup, tunnel or directory is changed.

## Rationale

The publisher QUIC listener is the first live QUIC component. A loopback
Go test exercises the same production code path (TLS 1.3, ALPN, PRQ1
header, PROBE dial, DATA relay) deterministically in CI without a phone,
directory or public tunnel. Using `demo.dir` matches the existing QUIC
tests and use case 7 diagrams.

## Alternatives rejected

- Reusing only `verify-quic-build.sh`: that runs the existing unit tests
  but does not print a dedicated live-verification pass line or exercise
  the full PROBE + DATA round trip in one named test.
- Starting a real directory or tunnel: out of scope for #413; resolver and
  local-proxy QUIC remain follow-ups.

## Verification

Checks: `./scripts/verify-quic-live.sh`,
`python3 scripts/ci_wiring_check.py`, `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`, and `./format.sh --check`.
The script prints `PASS verify-quic-live`.
