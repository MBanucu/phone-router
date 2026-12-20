# Signed trust bundle and bootstrap pinning

Epic 11 (#376) adds the directory-provided signed public trust bundle for
`.dir` local-CA TLS so `https://demo.dir` can work in a browser after trust
installation. Issue #377 defines the format, bootstrap pinning, rotation and
revocation model in [decision 0165](../decisions/0165-trust-bundle-design.md).
The directory endpoint (#378), local CA issuance (#379), NixOS module
trust-store installation (#381), local-proxy TLS termination (#380) and CA
rotation and revocation (#383) are implemented. NixOS module trust-store
installation is recorded in [decision
0169](../decisions/0169-nixos-trust-store-installation.md), CA rotation and
revocation in [decision
0171](../decisions/0171-ca-rotation-revocation.md) and local-proxy TLS
termination in [decision
0172](../decisions/0172-local-proxy-tls-termination.md). Browser trust
verification (#382) is implemented and recorded in [decision
0185](../decisions/0185-browser-trust-verification.md). Current local-proxy
TLS behavior remains raw passthrough (decision 0151) when no local CA leaf
files are configured.

## Relation to production TLS naming

[Decision 0158](../decisions/0158-tls-naming.md) keeps one operator-owned
public DNS domain `D` as the production namespace for `<service>.<D>` and
`registrar.<D>` with publicly trusted ACME DNS-01 certificates. The trust
bundle is the explicit `.dir` local-CA trust path for development and demo
names; it does not replace the owned-domain ACME path. See
[resolver](resolver.md), [architecture](architecture.md) and
[use-cases](use-cases.md).

## Trust roles and private-key boundary

- The **issuer** generates the local CA keypair and signs `.dir` leaf
  certificates. Leaf private keys stay on the local-proxy host.
- A separate **bundle signing key** (ECDSA P-256, `ES256`) signs the bundle.
  It is separate from the CA key so a signing-key compromise cannot issue
  certificates, and its public-key fingerprint is the bootstrap pin.
- The **directory** serves a pre-signed bundle file from app-private storage
  (`files/trust/bundle.json`) at `GET /_trust/bundle` (and `HEAD`), without
  a bearer token, with `Cache-Control: no-cache` and a quoted `ETag` equal
  to the SHA-256 hex of the exact envelope bytes; matching `If-None-Match`
  requests return 304. Other methods get 405; an unconfigured, missing,
  unreadable, oversized (over 64 KiB), malformed or private-key-bearing
  bundle gets 404 and is never served. The file is read per request, so a
  replaced bundle takes effect on the next request. `core.trust.
  TrustBundleEndpoint` is wired into `RouterHandler` and `RouterService`
  (`getFilesDir()` + `trust/bundle.json`), and no admin endpoint accepts or
  returns the bundle.

**The private certificate authority key must never be distributed by the
directory.** It stays in protected storage on the issuing device and never
appears in the bundle, any HTTP response, admin export/import, logs, audit
entries, errors or config printouts. The directory has no endpoint that
accepts, returns or proxies the CA private key or the bundle signing private
key. Bundles contain only public CA certificates, public signing key and
metadata; bundles with private-key material are rejected.

## Bundle format

The bundle is a strict JSON envelope of at most 64 KiB with unpadded
base64url fields: `schema` (`phone-router.trust-bundle.v1`), `signer`
(`algorithm: ES256`, `publicKeySpki` as DER SPKI), `payload` and `signature`.
The signature is an ECDSA-SHA256 DER signature over the ASCII domain
separator `phone-router.trust-bundle.v1\n` followed by the exact decoded
payload bytes.

The signed payload has no unknown fields: `generation` (positive monotonic
integer), `signerKeyId` (equal to `sha256:<hex>` of the signer DER SPKI),
`issuedAt`, `notBefore` and `expiresAt` (RFC 3339 UTC, lifetime at most
24 hours), `cas` (zero to eight public CA certificates with unique `id`,
certificate fingerprint and PEM), and `revokedCaFingerprints` (zero to 64
SHA-256 fingerprints). Verifiers require CA basic constraints, `keyCertSign`,
valid signatures and an unexpired certificate. Leaf certificates use
`serverAuth`, `.dir` wildcard or per-service names and a maximum 7-day
lifetime (preferably 24 hours); version 1 has no custom CRL/OCSP field.

## Bootstrap pinning and state

A bootstrap pin is `sha256:<64 lowercase hex>` over the DER SubjectPublicKeyInfo
of the bundle signing key. Pins live in the non-secret `trust.bootstrapPins`
client configuration (same setting in the NixOS module); there is no
trust-on-first-use and a bundle cannot add or change pins. The verifier
requires the bundle signer fingerprint to match a configured pin in
constant time, requires `signerKeyId` to match it, then verifies the
signature. Clients refresh at startup and at least every 5 minutes, require
a generation strictly higher than the cached one (identical replay is a
no-op), persist the highest generation and a revoked-CA fingerprint deny
list, replace the active CA set atomically, and fail closed on invalid,
mismatched, expired or unreachable-with-expired bundles.

## NixOS trust-store installation

`phone-router-agent trust install` (decision
[0169](../decisions/0169-nixos-trust-store-installation.md)) fetches the
signed bundle from `directoryUrl + /_trust/bundle` with no redirects and a
64 KiB bound, verifies it against the non-secret `trust.bootstrapPins` from
the agent config, and persists the accepted generation, envelope hash,
expiry and permanent revoked-CA deny list in mode `0600` `state.json`. It
atomically replaces `active-ca.pem` with the active public CA set and
optionally writes a combined system CA bundle from a base bundle plus the
active directory CAs. Identical replay is a no-op; lower generations,
changed same-generation content, resurrected revoked CAs, unpinned or
invalid bundles fail closed without changing an unexpired active set. If the
accepted bundle is expired and refresh fails, the active directory CA set is
cleared and only the base system roots remain.

The NixOS module exposes `services.phone-router-agent.trust.enable`,
`bootstrapPins`, optional `bundleUrl`, `stateDir` (default
`/var/lib/phone-router/trust`) and `interval` (default `5min`). It writes
the trust block into `/etc/phone-router/agent.json`, runs the oneshot
`phone-router-trust.service` and `phone-router-trust.timer` as the agent
user, and points `ssl/certs/ca-certificates.crt`, `ssl/certs/ca-bundle.crt`
and `pki/tls/certs/ca-bundle.crt` at the mutable combined bundle seeded from
`security.pki.caBundle`. See [NIX_FLAKE](../NIX_FLAKE.md).

## Rotation and revocation

Implemented by decision [0171](../decisions/0171-ca-rotation-revocation.md)
in the issuing side: `agent/localca` keeps a `ca-state.json` store with active
CA ids (`dir-local-ca-N`), a monotonic id counter and the permanent revoked
fingerprint deny list; `agent/trustbundle` signs bundles with a separate
ES256 key and continues the generation and deny list from the previous
bundle file.

- **Routine refresh**: same signing key and CAs, higher `generation`, new
  validity window before `expiresAt`. `phone-router-agent trust sign
  --ca-dir DIR --signer-key FILE --bundle-file FILE` publishes the next
  generation from the current CA state with a 24-hour validity window.
- **Signing-key rotation**: add the new pin to clients out-of-band while
  keeping the old pin, publish bundles signed by the new key, then remove the
  old pin and retire the old key. Pointing `trust sign` at a new signing key
  file publishes the next generation signed by the new key. A compromised
  signing key needs out-of-band pin removal; a signed bundle cannot revoke
  its own pin.
- **CA rotation**: `phone-router-agent ca rotate --dir DIR` creates a new CA
  with a new `id` (`ca-<id>-cert.pem` and mode `0600` `ca-<id>-key.pem`) and
  keeps the old CA active during overlap; `ca bundle` prints both CA
  certificates and `ca issue` signs new leaves with the newest active CA.
  `phone-router-agent trust sign` then publishes a bundle with both CAs, and
  after `ca revoke` a bundle with only the new CA and the old fingerprint in
  `revokedCaFingerprints`; old leaf certificates drain within their maximum
  lifetime.
- **Revocation**: `phone-router-agent ca revoke --dir DIR --id ID` removes
  the active CA, adds its fingerprint permanently to the deny list, and
  destroys its private key and certificate files. The signed bundle then
  removes the CA and carries the fingerprint in `revokedCaFingerprints`.
  Clients replace the active trust set, never re-trust a revoked fingerprint,
  and trust-store installers remove the revoked certificate. Leaf revocation
  relies on short lifetimes and CA rotation; browsers and OS trust stores are
  updated by their installer.

## Browser trust and verification

NixOS's patched NSS reads the system CA bundle
(`/etc/ssl/certs/ca-certificates.crt`), and the nixpkgs `custom-ca` test
checks that Firefox, Chromium and QtWebEngine trust `security.pki`
certificates. Because #381 points the system CA bundle paths at the mutable
combined bundle, NixOS browsers trust the active directory CA set after a
refresh and stop trusting revoked CAs on the next refresh; the module needs
no separate NSS database step.

Browsers or systems that keep their own trust store need the same public
active CA set installed there, and revoked CAs removed. The active public CA
PEM file is `<stateDir>/active-ca.pem` (default
`/var/lib/phone-router/trust/active-ca.pem`). Examples from a user session:

- Chromium on Linux reads an NSS database under `~/.pki/nssdb` (or
  `${XDG_DATA_HOME:-$HOME/.local/share}/pki/nssdb`). List it with
  `certutil -L -d sql:$HOME/.pki/nssdb`, add each active CA with
  `certutil -A -n "phone-router .dir CA <id>" -t "C,," -i active-ca.pem -d sql:$HOME/.pki/nssdb`,
  and delete the revoked nickname with `certutil -D -n <nickname> -d sql:$HOME/.pki/nssdb`.
- Firefox can install the active CA from a Firefox enterprise policy
  (`Certificates.Install` array in `policies.json`, using the native path to
  `active-ca.pem`; Firefox applies the trust string `CT,CT,` at startup) or
  by importing it in the Authorities tab. Prefer the policy path so revoked
  CAs disappear when the active file changes.

`phone-router-agent trust verify` (decision 0185) checks browser-style trust
for `https://demo.dir` against the CA bundle the browser reads and the
verified trust state:

```sh
phone-router-agent --config /etc/phone-router/agent.json trust verify \
  --name demo.dir --state-dir /var/lib/phone-router/trust
```

`--connect` defaults to `demo.dir:443` and `--ca-file` defaults to
`/etc/ssl/certs/ca-certificates.crt`. The command performs a TLS 1.2+ handshake
and verified-chain check for the exact `.dir` name (no HTTP request and no
bearer token). With `--state-dir` it also requires an unexpired accepted
trust state, every active CA fingerprint present in the browser CA bundle,
no revoked CA fingerprint still trusted by that bundle, and a server chain
rooted in an active directory CA. It exits 0 with a `browser trust verified`
summary, 1 fail-closed on any error (untrusted chain, hostname mismatch,
missing or revoked CA, expired state, non-active issuer) and 2 on usage
errors. A missing or expired trust state, private-key material in the CA
file, invalid `.dir` names and non-`host:port` addresses all fail closed.

## Full specification

The full specification, bounds, rationale and rejected alternatives are in
[decision 0165](../decisions/0165-trust-bundle-design.md) and [decision
0185](../decisions/0185-browser-trust-verification.md).
