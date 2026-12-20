---
title: "Host-key pinning and rotation handling (#398)"
description: "Add a strict client-side SSH host-key pin set for HostKeyAlias phone-router-ssh with out-of-band fingerprint verification, mode 0600 known_hosts files, fail-closed unknown and changed key handling, overlapping manual rotation stage and old-pin retirement, without restarting or reconfiguring sshd."
status: accepted
date: 2026-12-20
tags: [ssh, host-key, pinning, rotation, known-hosts, epic-13]
type: decision
---

# Host-key pinning and rotation handling (#398)

History: originally drafted as decision 0179; renumbered to 0180 after
[decision 0179](0179-ssh-publisher-registration.md) (#396 publisher
self-registration) merged, so each decision has one number.

Epic 13 (#394) brings the existing phone SSH service into the directory
network. [Decision 0177](0177-ssh-directory-name-trust-model.md) defines the
trust model: the user auth and SSH server identity stay with the existing
`sshd`, the endpoint lease and tunnel provider are untrusted carriers, and the
ed25519 host key is pinned out-of-band under `HostKeyAlias
phone-router-ssh`. Issue #398 implements the client-side pin file management
and manual rotation workflow. It never restarts or reconfigures `sshd` and
never changes its host key.

## Decision

- Add `agent/sshhostkey`, an Android-free Go package that parses exactly one
  OpenSSH `ssh-ed25519` public key, rejects private-key material, non-ed25519
  types, certificates, malformed or non-canonical base64, truncated or
  trailing key blobs and control characters, and computes the OpenSSH
  `SHA256:<43 unpadded base64 chars>` fingerprint.
- The trusted-channel pin is required on every pin and rotation stage command
  as `--fingerprint SHA256:...`. The computed key fingerprint must match it in
  constant time; a mismatch fails closed and writes nothing. There is no
  trust-on-first-use path and no default or remembered pin. The documented
  phone `sshd` fingerprint stays
  `SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`, but operators must
  pass the fingerprint they verified out-of-band.
- The dedicated known_hosts pin file is strict: fixed host alias
  `phone-router-ssh`, key type `ssh-ed25519`, mode `0600`, at most two
  overlapping keys, no wildcard, hash, negation, marker, comment or duplicate
  lines, no symlinks or non-regular files, and bounded size (16 KiB). Reads
  and writes fail closed on any violation and use atomic replacement for
  rotation updates.
- `Pin` creates a new pin file with exactly one line and refuses to overwrite
  an existing file. `Load` validates and lists the pinned keys. `Verify`
  parses a server public key and accepts it only when its key material equals
  a pinned key; unknown or changed keys fail closed with an error naming the
  observed fingerprint, never contacting the directory, proxy or tunnel
  provider for host-key trust.
- Manual host-key rotation is a two-step overlapping out-of-band re-pin.
  `StageRotation` requires an existing single-key pin file, a new key that
  differs from the current key and its trusted-channel fingerprint, then
  writes both lines so old and new keys both verify during the overlap.
  `RetireOld` requires exactly two pinned keys, removes only the named old
  fingerprint, refuses unknown fingerprints and never removes the last pinned
  key, leaving the new line. Endpoint, provider and candidate rotation does
  not change the pin file and needs no command; only a deliberate host-key
  change uses the overlap commands.
- Add CLI subcommands wired from the existing CLI entry point:
  `phone-router-agent ssh-hostkey pin --known-hosts FILE --public-key FILE
  --fingerprint SHA256:...`, `ssh-hostkey verify --known-hosts FILE
  [--server-key FILE]`, `ssh-hostkey stage-rotation ...` and `ssh-hostkey
  retire-old --known-hosts FILE --fingerprint SHA256:...`. Commands print
  only alias, fingerprint, key count and paths, never private key material,
  and exit 0 for success, 1 for fail-closed errors and 2 for usage errors.
- `StrictHostKeyChecking yes`, `HostKeyAlias phone-router-ssh`, the dedicated
  `UserKnownHostsFile` and `GlobalKnownHostsFile /dev/null` stay in the client
  SSH configuration. There is no disabled-checking or steady-state
  trust-on-first-use fallback. No code in this task invokes `sshd`, writes
  `sshd_config`, or generates or installs a host key on the phone.

## Rationale

OpenSSH already performs strict host-key verification during the SSH
handshake, but the client still needs a safe way to provision and rotate the
pin file without trust-on-first-use or weak permissions. Keeping the pin file
as one small strict format with fixed alias and trust-fingerprint checks lets
operators and automated configuration use the same tooling while failing
closed on every ambiguous file or key. The overlap stage matches the trust
model from decision 0177: an operator verifies the new key through a trusted
channel, adds it beside the old pin, deploys clients, and removes the old pin
only after every client is updated. Keeping endpoint rotation out of the pin
file preserves the single stable server identity across providers and
generations, and keeping `sshd` untouched satisfies the Epic 13 constraint.

## Alternatives rejected

- Trust-on-first-use enrollment in steady state: an on-path attacker on the
  untrusted tunnel carrier could pin its own key.
- Allowing `StrictHostKeyChecking no` or a proxy that trusts any observed host
  key: disables the only server identity layer for raw SSH.
- Storing the pin in the agent config or directory: the pin is per client and
  out-of-band; the directory and lease never authenticate the SSH server.
- Automatically replacing the old key in one command: removing the old pin
  before every client has the new one breaks rolling client updates; the
  two-step overlap keeps old and new accepted during the window.
- Loosening known_hosts parsing to accept wildcards, hashed hosts or arbitrary
  comment lines: a dedicated pin file has one fixed alias and strict content,
  so unexpected entries indicate tampering or misconfiguration.
- Rotating the `sshd` host key during endpoint rotation: that would require
  reconfiguring and restarting the existing phone `sshd`, which Epic 13
  forbids.

## Verification

Red Go tests failed before the package and CLI existed (missing `HostKey`,
`ParsePublicKey`, `FormatLine` and `ssh-hostkey` dispatch). Green tests are
`agent/sshhostkey/sshhostkey_test.go` and
`agent/cmd/phone-router-agent/ssh_hostkey_test.go`: parsing and fingerprint
format, rejected invalid key material, trusted fingerprint mismatch, strict
mode 0600 known_hosts loading, overwrite refusal, overlap staging, old-pin
retirement and fail-closed unknown/changed keys, plus CLI lifecycle,
usage and private-key redaction. `scripts/verify-ssh-hostkey.sh` runs the
built CLI and, when `sshd`/`ssh` exist, throwaway temporary `sshd` instances
to prove strict OpenSSH host-key verification, changed-key failure, overlap
and retirement; it never touches the real phone `sshd`. Checks: from
`agent/` `test -z "$(gofmt -l .)" && go vet ./... && go test ./...`;
repository `python3 scripts/ci_wiring_check.py`, `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check` and `./scripts/verify-ssh-hostkey.sh`.
