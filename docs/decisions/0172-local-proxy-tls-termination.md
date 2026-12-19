---
title: "Local-proxy TLS termination for .dir names (#380)"
description: "Local-proxy terminates client TLS for configured .dir names with leaf certificates from the device-local CA directory, validates the leaf and CA fail-closed, then forwards decrypted HTTP through the probed endpoint lease with per-service upstreamHostMode Host policy."
status: accepted
date: 2026-12-19
tags: [tls, local-proxy, local-ca, certificates, endpoint-lease, upstream-host-mode, epic-11]
type: decision
---

# Local-proxy TLS termination for .dir names (#380)

## Decision

- `agent/localproxy` accepts an optional `TLSCertDir` setting, exposed as
  `phone-router-agent local-proxy --tls-cert-dir DIR`. The directory layout is
  the device-local CA layout from #379/PR #393: `ca-cert.pem` holds the public
  CA certificate and each directory name has `<name>.cert.pem` and
  `<name>.key.pem`. Local-proxy reads only these public certificate and leaf
  key files; it never opens or needs `ca-key.pem`.
- Without `--tls-cert-dir`, behavior is unchanged: TLS clients still receive
  raw passthrough to the endpoint lease (decision 0151). This keeps the owned
  domain ACME path (decision 0158) and existing deployments unchanged.
- With `--tls-cert-dir DIR`, a TLS ClientHello for a configured `.dir` name is
  terminated locally: the proxy loads the normalized requested name's leaf,
  verifies it against `ca-cert.pem`, completes the TLS handshake, then reads
  the decrypted HTTP request. Forwarding then uses the same directory lookup,
  lease validation, probe/repeat and endpoint dial path as plain HTTP: HTTP to
  an HTTP lease is forwarded plaintext; HTTP to an HTTPS lease wraps the
  upstream connection with verified TLS to the endpoint hostname using the
  configured root pool; per-service `upstreamHostMode: "endpoint"` rewrites
  the decrypted request `Host` to the endpoint authority for HTTPS leases,
  while the default `preserve` keeps the client `Host` (decision 0164).
- Port 443 is reached by `--listen 127.0.0.1:443`; the loopback-only listen
  validation is unchanged and binding a privileged port needs the normal host
  privilege or `CAP_NET_BIND_SERVICE`.
- Fail closed: an absent, unreadable, symlinked, oversized, expired,
  not-yet-valid, wrong-name, non-`serverAuth` or wrong-CA leaf fails before
  lease lookup or dialing; a loose leaf key permission (wider than `0600`),
  missing/invalid CA certificate, non-directory path or unsafe certificate
  name fails closed; the decrypted HTTP `Host` must equal the TLS SNI name;
  handshake and decrypted head reads are bounded by the sniff timeout. No
  private key material is logged or returned in errors.
- Leaf and CA files are read per connection, so replacing files takes effect
  for the next connection without restart. Signed trust-bundle verification
  and pins remain #378; browser verification (#382) remains a separate
  follow-up, while NixOS trust-store installation (#381, decision 0169) and
  CA rotation/revocation (#383, decision 0171) are implemented separately.

## Rationale

Epic 11 (#376) needs `https://demo.dir` to work in a browser with a trusted
certificate. Terminating TLS in local-proxy with the per-name leaf issued by
the device-local CA (#379) lets the resolver answer `127.0.0.1` and the
browser reach the proxy on loopback port 443 with a certificate the local CA
trust bundle can vouch for. Reusing the existing probed endpoint lease path
and per-service Host policy keeps one forwarding path for plain and
terminated HTTP and makes Pinggy HTTPS leases work without a second
implementation. Loading the CA public certificate and leaf files only keeps
the CA private key out of the proxy process, and strict validation prevents
serving a stale, mismatched or over-permissive certificate.

## Alternatives rejected

- Require the CA private key in local-proxy to issue leaves on demand:
  contradicts the private-key boundary where the issuer keeps the CA key and
  consumers only hold leaf keys.
- One global certificate/key pair flag instead of the per-name directory
  layout: does not match the issued files, cannot serve multiple `.dir` names
  without editing one bundle, and complicates rotation.
- Terminate all TLS connections by default: breaks raw TLS passthrough,
  owned-domain ACME certificates and existing behavior for operators who do
  not configure local CA files.
- Trust the decrypted HTTP `Host` independently of the TLS SNI name: lets a
  connection authenticated for one name route to another configured name.
- Accept any certificate file without checking the local CA, validity window,
  name, server-auth usage or key permissions: serves unusable or unsafe
  certificates and hides rotation mistakes.

## Verification

Red: `go test ./localproxy` failed to build on missing `TLSCertDir` field;
`TestRunLocalProxyTerminatesTLSAndForwardsDecryptedRequest` failed because the
CLI did not accept `--tls-cert-dir`. Green: `go test ./localproxy ./config
./cmd/phone-router-agent` and full `go vet ./... && go test ./...` pass;
`TestTLSTerminationServesLocalCALeafAndForwardsDecryptedHTTP`,
`TestTLSTerminationForwardsDecryptedHTTPToHTTPSEndpointWithEndpointHostMode`,
`TestTLSTerminationRejectsInvalidLeafCertificatesFailClosed`,
`TestTLSTerminationRejectsHTTPHostMismatchedWithSNI`,
`TestNewServerValidatesTLSCertDirectoryFailClosed`,
`TestLocalProxyConfigWiresTLSCertDir` and the CLI test cover the behavior.
Wiki checks: `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`, `python3 -I _tools/links.py`.
