---
title: "NixOS module trust-store installation for the directory trust bundle (#381)"
description: "The Go agent verifies the signed directory trust bundle against bootstrap pins, keeps generation and revoked-CA state, and the NixOS module installs the active public CA set into a mutable combined system CA bundle refreshed every five minutes while removing revoked CA certificates."
status: accepted
date: 2026-12-19
tags: [tls, trust-bundle, nixos, trust-store, certificates, rotation, revocation, epic-11]
type: decision
---

# NixOS module trust-store installation for the directory trust bundle (#381)

History: originally drafted as decision `0168`; renumbered to `0169` when
rebased onto main's QUIC data plane decision [0168](0168-quic-data-plane-fallback.md)
so each decision has one number.

## Decision

- Add `agent/trustbundle` and `phone-router-agent trust install` to consume
  the signed public trust bundle from decision
  [0165](0165-trust-bundle-design.md) at `GET /_trust/bundle`. The verifier
  enforces the strict envelope and payload format, unpadded base64url,
  `ES256` signature over the domain separator, at least one out-of-band
  `trust.bootstrapPins` SPKI SHA-256 pin, `signerKeyId` equality, the UTC
  validity window, CA basic constraints, `keyCertSign`, CA self-signatures,
  certificate fingerprints and expiry. It rejects private-key material,
  unknown or duplicate JSON fields, redirects, bundles over 64 KiB and any
  active CA fingerprint that is also revoked.
- The installer keeps non-secret state in a mode `0600` `state.json` inside
  the configured state directory: the highest accepted generation, envelope
  SHA-256, expiry and the permanent revoked-CA fingerprint deny list. It
  rejects lower generations, changed content at the same generation and any
  bundle that resurrects a revoked CA fingerprint. An identical replay is a
  no-op. An accepted bundle atomically replaces `active-ca.pem` with the
  active public CA certificates and replaces the combined system CA bundle,
  so revoked certificates disappear rather than accumulating. On refresh or
  verification failure the previous unexpired active set stays unchanged; if
  the accepted state is expired, the active CA set and directory entries in
  the combined system bundle are cleared fail-closed.
- The agent config gains non-secret `trust.bootstrapPins` and an optional
  `trust.bundleUrl` override; the default bundle URL is `directoryUrl` plus
  `/_trust/bundle`. `--print-config` includes the non-secret trust block.
- The NixOS module exposes `services.phone-router-agent.trust` with `enable`,
  required non-empty `bootstrapPins` (`sha256:<64 lowercase hex>`),
  optional `bundleUrl`, `stateDir` defaulting to
  `/var/lib/phone-router/trust`, and `interval` defaulting to `5min`. It
  writes the trust block into `/etc/phone-router/agent.json`, runs the
  oneshot `phone-router-trust.service` as the configured agent user, and
  enables `phone-router-trust.timer` on boot and every interval.
- The module points the NixOS trust-store paths (`ssl/certs/ca-certificates.crt`,
  `ssl/certs/ca-bundle.crt`, `pki/tls/certs/ca-bundle.crt`) at the mutable
  combined bundle file. The installer builds that file from
  `security.pki.caBundle` (NixOS roots and configured PKI certificates) plus
  the active directory CA set. `systemd.tmpfiles` seeds the combined file
  from `security.pki.caBundle` before services start and keeps the state
  directory owned by the agent user. Browsers with their own trust stores and
  the browser verification task remain #382.

## Rationale

The NixOS per-system trust store is built from `security.pki` at rebuild
time, so a periodic installer cannot update the store by changing a Nix
store path. Pointing the standard system CA bundle paths at a mutable file
built from `security.pki.caBundle` preserves NixOS roots and configured extra
CAs while letting the verified active directory CA set refresh every five
minutes without a rebuild. Replacing the combined file atomically removes
revoked CA certificates on the next refresh, and clearing directory CAs when
the accepted bundle expires keeps the trust decision fail-closed. Keeping
bundle verification and state in the Go binary makes the strict format,
rollback, revocation and expiry rules testable without Nix.

## Alternatives rejected

- Rebuilding the NixOS system on every bundle refresh: couples a five-minute
  trust refresh to a full system switch and cannot handle an unreachable
  directory fail-closed.
- Adding the directory CA to `security.pki.certificates` at evaluation time:
  the bundle expires within 24 hours and cannot be refreshed at runtime
  without an impure evaluation or rebuild.
- Appending new CA certificates to previous trust stores: would leave revoked
  CA certificates trusted and contradict decision 0165.
- Trusting the directory CA PEM without verifying the signed bundle and pins:
  permits an unverified CA install and contradicts the bootstrap pinning
  model.

## Verification

Red Go tests covered the missing `trustbundle` verifier/installer and CLI
(`undefined: Verify`, `undefined: Schema`, `undefined: LoadTrustSettings`, and
usage exit code `2` for `trust install`). Green tests:
`TestVerifyAcceptsSignedBundleWithPinnedKey`,
`TestVerifyRejectsWrongBootstrapPin`, `TestVerifyRejectsTamperedPayload`,
`TestVerifyRejectsExpiredBundle`, `TestVerifyRejectsPrivateKeyMaterial`,
`TestVerifyRejectsRevokedActiveCA`, `TestVerifyRejectsUnknownPayloadField`,
`TestInstallFetchesVerifiesAndReplacesActiveCAs`,
`TestInstallRejectsRollbackAndKeepsPreviousActiveSet`,
`TestInstallTreatsIdenticalReplayAsNoOp`,
`TestInstallRejectsResurrectingRevokedCA`,
`TestInstallFailsClosedWhenRefreshFailsAfterExpiry`,
`TestFetchRejectsRedirectAndOversizedBundle`, config trust settings tests,
and CLI `trust install` tests. Go checks: `gofmt -l .`, `go vet ./...`,
`go test ./...`. Repository checks: `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`, `python3 -I _tools/links.py`,
`python3 -I _tools/index.py docs/decisions`. NixOS module evaluation was not
run locally because Nix is not installed in the Termux environment.
