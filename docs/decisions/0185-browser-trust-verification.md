---
title: "Browser trust verification for https://demo.dir (#382)"
description: "The Go agent verifies browser-style trust for a .dir HTTPS endpoint against the installed system/browser CA bundle and verified trust state, failing closed on untrusted chains, missing or revoked CAs, expired state and non-active issuers, while NixOS browsers follow the system bundle paths wired by the trust installer."
status: accepted
date: 2026-12-19
tags: [tls, trust-bundle, browser, certificates, verification, epic-11]
type: decision
---

# Browser trust verification for https://demo.dir (#382)

## Decision

- Add `trustbundle.VerifyBrowserTrust` and the
  `phone-router-agent trust verify` CLI mode. The command verifies that a
  TLS server for a `.dir` directory name (for example `demo.dir`) is trusted
  the way a browser trusts it: the certificate chain must verify against the
  browser/system CA bundle (`--ca-file`, default
  `/etc/ssl/certs/ca-certificates.crt`), with TLS 1.2 or newer, a matching
  server name, a valid `serverAuth` leaf and an unexpired chain.
- `--connect HOST:PORT` overrides the dial address (default
  `<name>:443`, so split DNS resolves `demo.dir` to the local-proxy). The
  command performs the TLS handshake and verified-chain check only; it sends
  no HTTP request and no bearer token.
- With `--state-dir DIR` the command also verifies the accepted trust state
  from decision [0169](0169-nixos-trust-store-installation.md): `state.json`
  must exist with an accepted generation and an unexpired expiry, the active
  CA file must contain valid unexpired CA certificates, every active CA
  fingerprint must be present in the browser CA bundle, no revoked CA
  fingerprint from the persistent deny list may still be trusted by that
  bundle, and the server chain must be rooted in an active directory CA.
- All failures fail closed with exit code 1 and a message on stderr; usage
  errors exit 2; success prints one `browser trust verified ...` line with
  the normalized name, address, issuer and leaf SHA-256 fingerprints, leaf
  expiry and whether the trust state was checked, and exits 0. Private key
  material is never read from or printed by the command; the active CA file
  must be a regular non-symlink file and the CA bundle is size-bounded.
- On NixOS, browsers use the system CA bundle through NixOS's patched NSS
  (the nixpkgs `custom-ca` test verifies Firefox, Chromium and QtWebEngine
  against `security.pki`). Because #381 points
  `/etc/ssl/certs/ca-certificates.crt`, `/etc/ssl/certs/ca-bundle.crt` and
  `/etc/pki/tls/certs/ca-bundle.crt` at the mutable combined bundle,
  `https://demo.dir` is trusted in those browsers after a bundle refresh and
  revoked directory CAs are removed on the next refresh; the module needs no
  separate NSS database step. Browsers or operating systems that keep their
  own trust store need the same public active CA set installed there; the
  wiki documents the Chromium/Firefox trust-store steps.
- Directory `/_trust/bundle` distribution (#378), local-proxy TLS
  termination on port 443 (#380) and CA rotation/revocation implementation
  (#383) remain separate tasks. `trust verify` expects a TLS listener that
  serves the `.dir` name and works once local-proxy TLS termination lands.

## Rationale

Browser trust depends on both the browser trust store and the verified trust
state, not only on the server certificate. Checking the chain against the
same CA bundle the browser reads, requiring every active bundle CA to be
present and every revoked CA to be absent, and requiring the leaf to come
from an active bundle CA catches a stale trust store, a missed revocation or
an unrelated system root before a user opens the browser. Keeping the check
in the Go agent makes these fail-closed rules deterministic and testable
without a browser, while the NixOS system bundle wiring makes ordinary
browsers trust `https://demo.dir` automatically.

## Alternatives rejected

- Trusting only the server certificate without comparing it to the verified
  trust state: would accept a leaf from an unrelated system root or a CA
  that the directory has already revoked.
- Launching a real browser in automated checks: needs a display or large
  browser binary and is flaky on CI and Termux; a browser-equivalent TLS
  verification plus the documented NixOS NSS behavior is deterministic.
- Copying active CAs into each user's NSS databases from the system service:
  the service runs as the agent user, per-user browser databases are not
  stable targets, and NixOS browsers already read the system bundle.
- Treating an expired or missing trust state as trusted: contradicts the
  fail-closed expiry and rollback rules from decision 0165.

## Verification

Red: `go test ./trustbundle ./cmd/phone-router-agent` failed on undefined
`VerifyBrowserTrust`/`BrowserVerifyOptions` and `trust verify` exiting 2
with the `trust install`-only usage. Green: `cd agent && test -z
"$(gofmt -l .)" && go vet ./... && go test ./...` passes. Tests cover
trusted `demo.dir`, untrusted CA, hostname mismatch, missing active CA in
the bundle, revoked CA still in a trust store, expired trust state, leaf
from a non-active bundle CA, invalid input, and the CLI install-then-verify
flow with an untrusted certificate and missing name. Repository checks:
`python3 scripts/wiki_lint.py`, `python3 scripts/wiki_log_index.py --check`,
`python3 -I _tools/links.py`, `python3 -I _tools/index.py docs/decisions`.
NixOS browser launch was not run locally because Nix and a browser test VM
are not available in Termux.
