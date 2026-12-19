---
title: "Signed public trust bundle format and bootstrap pinning for .dir TLS (#377)"
description: "Define a signed JSON trust bundle for .dir local CA certificates with out-of-band bootstrap key pins, monotonic generations, overlapping CA rotation and persistent revocation, while the private CA key never leaves the issuing device and is never distributed by the directory."
status: accepted
date: 2026-12-19
tags: [tls, trust-bundle, bootstrap-pinning, certificate-authority, rotation, revocation, directory, resolver, epic-11]
type: decision
---

# Signed public trust bundle format and bootstrap pinning for .dir TLS (#377)

## Scope and relation to earlier decisions

Epic 11 (#376) makes `https://demo.dir` usable in a browser without
certificate warnings by having the directory provide a signed public trust
bundle for the `.dir` local CA, with resolver/local-proxy TLS termination,
bootstrap pinning, rotation, revocation and trust-store installation.
This task (#377) defines the bundle format, pinning, rotation and revocation
model only.

[Decision 0158](0158-tls-naming.md) keeps one operator-owned public DNS domain
`D` as the production namespace for `<service>.<D>` and `registrar.<D>` with
publicly trusted ACME DNS-01 certificates. This record does not replace that
owned-domain production path. It defines the directory-provided trust-bundle
mechanism for `.dir` local-CA TLS; where decision 0158 called `.dir` local CA
an undocumented development fallback with no client trust-store install, this
record supersedes that limitation for `.dir` only. Follow-up tasks implement
the directory endpoint (#378), local CA issuance (#379), local-proxy TLS
termination on port 443 (#380), NixOS trust-store installation (#381),
browser trust verification (#382) and CA rotation/revocation (#383). No
production code or live setup changes in this task.

## Trust roles and private-key boundary

- **Issuer**: the device or role that generates the local CA keypair and
  signs `.dir` leaf certificates. The issuer keeps the private CA key in
  protected storage on the issuing device (app-private file mode 0600 or
  platform secure storage, never in the repository or configuration
  examples).
- **Bundle signer**: a separate ECDSA P-256 key that signs the trust bundle.
  It is separate from the CA key so that a compromised bundle signer cannot
  issue TLS certificates, and rotating it does not replace the CA. Its public
  key fingerprint is the out-of-band bootstrap pin.
- **Directory**: serves the signed public bundle at `GET /_trust/bundle`.
  The directory serves a pre-signed bundle file from app-private storage; it
  does not need the CA private key or the bundle signing private key to serve
  it.
- **Local-proxy consumer**: owns its leaf private key, obtains a signed leaf
  certificate from the issuer (for example by CSR), presents the leaf when
  terminating `.dir` TLS, and verifies the bundle before trusting or serving.

**The private certificate authority key must never be distributed by the
directory.** It must not appear in the bundle, any directory HTTP response,
admin export/import, logs, audit entries, error messages or config printouts.
The bundle contains only public CA certificates, public signing key material,
metadata and revocation data. The directory has no endpoint that accepts,
returns or proxies the private CA key or the bundle signing private key. A
verifier rejects any bundle that contains private-key blocks or fields, and
leaf private keys stay on the local-proxy host and are never sent to the
directory.

## Bundle format

The bundle is a strict JSON envelope, at most 64 KiB, using unpadded
base64url (RFC 4648 section 5) for binary fields:

```json
{
  "schema": "phone-router.trust-bundle.v1",
  "signer": {
    "algorithm": "ES256",
    "publicKeySpki": "<base64url DER SubjectPublicKeyInfo>"
  },
  "payload": "<base64url UTF-8 JSON payload>",
  "signature": "<base64url DER ECDSA-SHA256 signature>"
}
```

The signature is computed over the ASCII domain separator
`phone-router.trust-bundle.v1\n` concatenated with the exact decoded payload
bytes. This avoids cross-protocol signature reuse and JSON canonicalization
differences between Go and Java. Only `ES256` (ECDSA P-256 with SHA-256, DER
ECDSA signature) is accepted in version 1; the signer public key is DER
SubjectPublicKeyInfo, and its key identifier is
`sha256:<lowercase hex SHA-256 of the DER SPKI>`.

The signed payload is strict UTF-8 JSON with these required fields and no
unknown fields:

```json
{
  "generation": 7,
  "signerKeyId": "sha256:<64 lowercase hex>",
  "issuedAt": "2026-12-19T12:00:00Z",
  "notBefore": "2026-12-19T12:05:00Z",
  "expiresAt": "2026-12-20T12:05:00Z",
  "cas": [
    {
      "id": "dir-local-ca-1",
      "fingerprint": "sha256:<SHA-256 of DER CA certificate>",
      "certificatePem": "-----BEGIN CERTIFICATE-----\n...\n-----END CERTIFICATE-----\n"
    }
  ],
  "revokedCaFingerprints": [
    "sha256:<SHA-256 of DER revoked CA certificate>"
  ]
}
```

- `generation` is a positive integer that increases for every new bundle
  content from the same directory identity. Clients persist the highest
  accepted generation and reject lower or equal generations as rollback;
  an identical replay of the accepted bundle is a no-op.
- Timestamps are RFC 3339 UTC seconds ending in `Z`, with
  `issuedAt <= notBefore < expiresAt`. Bundle lifetime is at most 24 hours;
  clients refresh at startup and at least every 5 minutes while running, and
  fail closed on a bundle outside its validity window.
- `cas` contains zero to eight active public CA certificates. Each entry has a
  bounded printable `id` unique within the bundle, a certificate fingerprint
  equal to the SHA-256 of the DER certificate, and exactly one PEM
  `CERTIFICATE` block. Verifiers parse the X.509 certificate and require CA
  basic constraints, `keyCertSign` key usage and an unexpired certificate.
  An `id` is never reused for a different certificate.
- `revokedCaFingerprints` contains zero to 64 CA certificate fingerprints.
  A revoked CA is removed from `cas` and permanently added to this list.
- Verifiers reject unknown fields, duplicate JSON keys, malformed base64url,
  oversized input, invalid certificates, `signerKeyId` mismatch, invalid
  signatures and any private-key material.
- Leaf certificates are standard X.509 server certificates issued under an
  active CA for `.dir` names (wildcard or per-service), with `serverAuth`
  extended key usage and a maximum lifetime of 7 days, preferably 24 hours.
  There is no custom CRL or OCSP field in version 1; short lifetimes and CA
  rotation bound leaf-key compromise.

## Bootstrap pinning

The root of trust is an out-of-band pin set, never trust-on-first-use and
never a pin learned from a bundle or directory response. A pin is
`sha256:<64 lowercase hex>` over the DER SubjectPublicKeyInfo of the bundle
signing public key. Clients configure one or more pins in the non-secret
`trust.bootstrapPins` list (the NixOS module exposes the same setting). The
verifier computes the fingerprint of `signer.publicKeySpki`, requires it in
the configured pin set with constant-time comparison, requires the payload
`signerKeyId` to equal that fingerprint, and then verifies the signature.
HTTPS to the directory is useful for transport privacy but is not the trust
anchor; the pinned signature is.

A bundle cannot add, replace or remove pins. Pin changes happen out-of-band
through client configuration or NixOS deployment. If no configured pin
matches, or the bundle is invalid or expired, the client keeps its previous
accepted unexpired state and fails closed; it never installs an unverified
CA.

## Directory endpoint and state handling

The directory exposes `GET /_trust/bundle` (and `HEAD`) without requiring a
bearer token because the bundle contains only public, signed material.
Clients do not send their gadget token to this endpoint. Other methods return
405; an unconfigured or unreadable bundle returns 404; the response is
`application/json` with `Cache-Control: no-cache` and an `ETag` equal to the
SHA-256 of the exact envelope bytes. Clients require HTTP 200 with no
redirects, apply the 64 KiB bound and verify the envelope before use.
Conditional `If-None-Match` requests may use 304 to avoid refetching the same
bundle.

After accepting a bundle, a client atomically replaces its active CA trust
set with the bundle's `cas` entries, removes revoked CA fingerprints and
persists the revoked fingerprint deny list and highest generation. A CA
fingerprint that was accepted as revoked is never trusted again by that
client, even if an older signed bundle reappears. The NixOS trust installer
and browser trust consumers apply the same active set rather than appending
to previous CA certificates.

## Rotation model

1. **Routine bundle refresh**: keep the same signing key and CA certificates,
   increment `generation`, and issue a fresh bundle before `expiresAt`.
2. **Signing-key rotation**: generate a new bundle signing key; add its
   fingerprint to every client's out-of-band `trust.bootstrapPins` while
   keeping the old pin; publish bundles signed by the new key; after clients
   are deployed, remove the old pin and retire the old signing key. Because a
   client accepts any configured pin and enforces monotonic generations, the
   overlap is safe. A compromised old signing key is handled by removing its
   pin out-of-band; the bundle format has no self-service pin update.
3. **CA rotation**: generate a new CA key and certificate on the issuing
   device with a new `id`; publish a bundle containing both old and new CA
   certificates; issue new leaf certificates under the new CA while old
   leaves drain within their maximum 7-day lifetime; then publish a bundle
   with only the new CA and the old CA fingerprint in
   `revokedCaFingerprints`. Destroy the old CA private key on the issuing
   device after retirement. Clients trust both CAs during overlap and stop
   trusting the old CA as soon as the new bundle is applied.
4. **Leaf rotation**: local-proxy rotates leaf certificates automatically
   before expiry under an active CA. Leaf private keys are generated locally
   and never leave the local-proxy host.

## Revocation model

- **CA revocation** is a new signed bundle that removes the CA certificate
  from `cas` and adds its fingerprint to `revokedCaFingerprints`. Clients
  refresh at least every 5 minutes, replace the active trust set and persist
  the deny list. Local-proxy refuses to present a leaf whose issuer is not an
  active CA, and trust-store installers remove the revoked certificate.
- **Bundle/signing-key revocation** is an out-of-band pin removal because a
  bundle cannot change its own trust anchor. After removal, bundles signed
  by the old key fail verification.
- **Emergency revocation**: publish the new bundle immediately. A reachable
  client applies it within the bounded refresh interval; an unreachable
  directory cannot deliver new bundles, so clients keep the last accepted
  unexpired bundle until `expiresAt` and then fail closed for trust
  decisions. Leaf certificates remain bounded by their 7-day maximum
  lifetime, and rotating the CA limits the effect of a compromised leaf or
  CA key. Browsers and system trust stores that cache installed CA
  certificates are updated by their trust installer (task #381/#382) with the
  revoked CA removed.

## Rationale

A signed envelope with a base64url payload gives one deterministic byte
string for both Go and Java verifiers without depending on JSON key order.
ECDSA P-256 with SHA-256 is available in Go and on the Android/JVM targets
without adding dependencies. Separating the bundle signing key from the CA
key limits the blast radius of a signing-key compromise and lets bundle
signing rotate independently of certificate issuance. Serving a pre-signed
bundle keeps private key material off the directory distribution surface by
construction. Out-of-band pinning avoids trust-on-first-use on an untrusted
or compromised directory path, monotonic generations prevent rollback, and a
persistent revoked-fingerprint deny list prevents resurrection of a revoked
CA. Overlapping CA certificates allow zero-downtime rotation, and short-lived
leaf certificates avoid building a custom CRL/OCSP service for `.dir`.

## Alternatives rejected

- Trust-on-first-use or learning the signing key from the first bundle:
  a directory compromise or on-path attacker could bootstrap its own CA.
- Signing bundles with the CA private key: couples bundle signing to CA
  rotation and exposes the CA signing operation on the distribution path;
  a separate pinned bundle signing key is smaller and independently rotatable.
- Unsigned certificate list over HTTPS: makes trust depend only on directory
  transport and offers no pin or rollback protection.
- JWS/JWK or CBOR canonicalization: adds format and canonicalization
  complexity across Go and Java without a benefit over a base64url payload and
  explicit ES256 signature.
- Embedding private CA or leaf keys in the bundle or serving them from an
  admin endpoint: violates the private-key boundary; the directory must
  distribute only public material.
- Custom CRL/OCSP in version 1: browsers and OS trust stores do not consume a
  custom bundle revocation list, and short-lived leaf certificates plus CA
  rotation cover revocation with less moving parts.
- Reusing a CA `id` or resurrecting a revoked fingerprint in a later bundle:
  breaks client identity, revocation state and rollback protection.

## Scope and follow-ups

Docs and decision record only. Follow-up implementation tasks are #378
(directory `/_trust/bundle` endpoint), #379 (local CA issuance for `.dir`
certificates), #380 (local-proxy TLS termination on port 443), #381 (NixOS
module trust-store installation), #382 (browser trust verification for
`https://demo.dir`) and #383 (CA rotation and revocation). No production code,
config, live phone setup, ngrok domain or sshd changes in this task.

## Verification

Docs-only change. The checks are `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`,
`python3 -I _tools/index.py docs/decisions`, `python3 -I _tools/links.py` and
`python3 scripts/use_case_svgs.py`. No production code or testable behavior
changes, so `no-test-required` applies.
