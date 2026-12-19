---
title: "Local CA issuance for .dir certificates (#379)"
description: "The Go agent creates a local P-256 CA and issues .dir leaf certificates, storing private keys mode 0600 and exposing only the public trust bundle."
status: accepted
date: 2026-12-19
tags: [tls, local-ca, certificates, agent, epic-11]
type: decision
---

# Local CA issuance for .dir certificates (#379)

## Decision

- Add `agent/localca` to the Go gadget agent as the local certificate
  authority for `.dir` development directory names. `.dir` remains a local
  development namespace; owned-domain production TLS stays as decided in
  [decision 0158](0158-tls-naming.md).
- `LoadOrCreate(dir)` loads an existing CA or creates a self-signed ECDSA
  P-256 CA valid for 10 years with CA basic constraints and certificate
  signing/CRL signing key usage. The CA certificate is stored as
  `ca-cert.pem` and is the public trust bundle; the CA private key is stored
  as `ca-key.pem` with mode `0600`.
- `Issue(name)` validates that the normalized name is a valid DNS name ending
  in `.dir`, then creates an ECDSA P-256 leaf certificate valid for 90 days
  (capped at the CA expiry) with the exact name as CommonName and DNS SAN,
  DigitalSignature key usage and ServerAuth extended key usage. The leaf
  certificate is stored as `<name>.cert.pem`; the leaf private key is stored
  as `<name>.key.pem` with mode `0600`.
- Private keys are written atomically with mode `0600` and are never returned
  by issuance, rendered by authority formatting, printed by the CLI or sent
  to the directory. `TrustBundlePEM()` contains only the public CA
  certificate. Loading fails closed on incomplete CA state, non-regular or
  symlinked key files, key permissions wider than `0600`, a key/certificate
  mismatch or an expired CA.
- Add `phone-router-agent ca bundle --dir DIR` to ensure the CA exists and
  print only the public CA certificate, and `phone-router-agent ca issue
  --dir DIR --name demo.dir` to issue leaf files and print only their paths.
- Trust-bundle distribution (#378), local-proxy TLS termination (#380),
  NixOS trust installation (#381), browser trust verification (#382) and CA
  rotation/revocation (#383) remain separate follow-up work.

## Rationale

The local-proxy must terminate TLS for `https://demo.dir` with a
certificate that browsers trust without per-connection warnings. Keeping a
device-local CA and issuing short-lived per-name leaf certificates gives a
small, auditable issuing surface while the CA private key never leaves the
issuing device. The public CA certificate is the only value safe to publish
to the directory, and explicit file names and fail-closed permission checks
keep private-key handling testable.

## Alternatives rejected

- Shipping a shared CA private key or committing key material to the repo:
  exposes every device and contradicts the never-leaves-device rule.
- Printing or returning the generated private key from the CLI/package API:
  makes accidental logging or directory disclosure too easy.
- Issuing certificates for non-`.dir` names or invalid hostnames: widens the
  local CA scope beyond the development directory namespace.
- Allowing loose private-key permissions on load: silently accepts keys
  readable by other users.

## Verification

`agent/`: `test -z "$(gofmt -l .)" && go vet ./... && go test ./...`;
red/green tests cover CA creation and reuse, mode `0600` storage, public-only
trust bundle, leaf verification and SAN, invalid `.dir` names, redacted
formatting and CLI output. Wiki checks: `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`, `python3 -I _tools/links.py`,
`python3 scripts/ci_wiring_check.py`, `./scripts/verify-ci-gates.sh`.
