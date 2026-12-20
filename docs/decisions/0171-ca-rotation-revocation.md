---
title: "CA rotation and revocation for the directory trust bundle (#383)"
description: "The local CA store rotates with overlapping CAs, revokes old CAs permanently into a deny list and destroys revoked private keys, and an ES256 publisher signs strictly newer trust bundles from that state with a separately stored bootstrap-pinned signing key."
status: accepted
date: 2026-12-19
tags: [tls, trust-bundle, local-ca, rotation, revocation, signing, epic-11]
type: decision
---

# CA rotation and revocation for the directory trust bundle (#383)

History: originally drafted as decision `0170`; renumbered to `0171` when
rebased onto main's directory network graph decision
[0170](0170-directory-network-graph.md) so each decision has one number.

## Decision

- Extend `agent/localca` with a persistent CA store in `ca-state.json`
  (mode `0600`) that records `nextCaNumber`, the ordered `activeCas` entries
  (`id`, `certificateFile`, `privateKeyFile`) and the permanent
  `revokedCaFingerprints` deny list. Existing `ca-cert.pem`/`ca-key.pem`
  stores are adopted as `dir-local-ca-1`; new CAs use the id
  `dir-local-ca-N` and files `ca-<id>-cert.pem` and `ca-<id>-key.pem`.
- `TrustBundlePEM()` now returns all active CA certificates in creation
  order. `Issue(name)` signs new leaf certificates with the newest active
  CA and fails closed when no active CA remains.
- `Rotate()` creates a new P-256 CA with the next unused id and appends it
  to the active set while keeping the previous CA active, so old and new
  leaves verify during the overlap. It refuses a ninth active CA, writes the
  new key with mode `0600`, and saves the state atomically; a failed state
  write removes the new files.
- `Revoke(id)` removes an active CA, adds its certificate fingerprint to the
  permanent deny list, saves the state atomically, then destroys its private
  key file and certificate file. Revoking an unknown id fails closed.
  Revoking the last active CA is allowed; new issuance then fails closed
  until `Rotate()` creates a replacement. Revoked ids are never reused.
- Loading the store fails closed on malformed or unknown state fields, unsafe
  file names, duplicate ids or fingerprints, an active CA that is also
  revoked, an id at or above `nextCaNumber`, missing or symlinked files,
  loose key permissions, mismatched key/certificate pairs and expired CAs.
- Add `agent/trustbundle` signing support: `LoadOrCreateSigningKey` loads or
  creates a separate ECDSA P-256 bundle signing key stored with mode `0600`
  and redacted in formatting; its SPKI SHA-256 is the out-of-band
  `trust.bootstrapPins` pin. `Publisher.Publish` reads the previous bundle
  in `BundleFile` to continue the highest generation and the permanent
  revoked fingerprint deny list, merges new revoked fingerprints, validates
  active CAs against revocation, validity and CA constraints, builds the
  strict envelope from decision [0165](0165-trust-bundle-design.md) with a
  24-hour default/maximum lifetime, signs it over the domain separator,
  self-verifies it with its own pin and atomically replaces the bundle file.
  A malformed previous bundle or invalid input fails closed without writing.
- Generation strictly increases on every publish. Signing-key rotation uses
  a new signing key file to publish the next generation from the same bundle
  file; clients with both overlapping pins accept the bundle, and a bundle
  never adds or removes pins.
- Add `phone-router-agent ca rotate --dir DIR`, `ca revoke --dir DIR --id
  ID` and `trust sign --ca-dir DIR --signer-key FILE --bundle-file FILE`.
  The commands print only ids, fingerprints, pins, counts and paths, never
  private key material.
- The directory endpoint (#378), local-proxy TLS termination (#380) and
  browser trust verification (#382) remain separate follow-up tasks; the
  signed bundle file written by `trust sign` is the pre-signed input for the
  directory endpoint.

## Rationale

Rotation is a two-step overlap so zero-downtime replacement is possible:
publish both CAs, move new leaves to the new CA, then revoke the old CA into
the permanent deny list and destroy its private key. Persisting the CA store
in strict JSON makes revocation and id monotonicity survive restarts and
fail closed if the state is tampered with. Keeping bundle signing in a
separate key with monotonic generations preserves the trust model of
decision 0165: compromise of the signing key cannot issue certificates,
rotate the CA, or rewrite client pins. Reading generation and revoked state
from the previous bundle avoids a second state file that could diverge, and
self-verifying the signed output before the atomic write catches format
mistakes before clients see them.

## Alternatives rejected

- Replacing the CA in place without an overlap: old leaf certificates would
  stop verifying before they expire.
- Reusing a CA id or dropping revoked fingerprints from later bundles:
  breaks client identity, deny-list monotonicity and rollback protection.
- Keeping the retired CA private key on disk: a retired key that can still
  issue leaves defeats rotation and revocation.
- A separate issuer state file for generation and deny list next to the
  bundle file: two copies of the same fact can diverge and reset the
  generation on deletion.
- Signing bundles with the CA private key: couples bundle signing to CA
  rotation and contradicts decision 0165.
- Resetting the generation when the previous bundle is unreadable: a
  corrupted bundle file must fail closed instead of rolling clients back.

## Verification

Red Go tests failed with missing `ActiveCAs`, `Rotate`, `Revoke`,
`Publisher`, `LoadOrCreateSigningKey` and the new CLI commands. Green tests
cover CA overlap and issuance under the new CA, revocation deny list and key
destruction, revoking the last CA and replacing it, rejected tampered state,
the eight-CA cap, signed bundle verification and monotonic generation, CA
overlap then revocation and resurrection blocking, signing-key rotation with
overlapping pins, signing-key permissions/redaction, malformed previous
bundle and lifetime/expiry/limit failures, and CLI `ca rotate`, `ca revoke`
and `trust sign` including private-key redaction. Checks: from `agent/`
`test -z "$(gofmt -l .)" && go vet ./... && go test ./...`; repository
checks `python3 scripts/wiki_lint.py`, `python3 scripts/wiki_log_index.py
--check`, `python3 -I _tools/links.py`, `python3 scripts/ci_wiring_check.py`.
