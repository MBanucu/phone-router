---
title: "TLS naming: owned-domain directory and registrar names (#339)"
description: "Directory names `<service>.<owned-domain>` and the virtual registrar hostname `registrar.<owned-domain>` share one operator-owned public DNS domain; publicly trusted wildcard certificates come from ACME DNS-01, so clients need no local CA trust."
status: accepted
date: 2026-12-19
tags: [tls, naming, dns, directory, resolver, registrar, epic-10]
type: decision
---

# TLS naming: owned-domain directory and registrar names (#339)

## Decision

- Use one operator-owned public DNS domain `D` as the single naming
  namespace for the directory network:
  - Directory names are `<service>.<D>`: one lowercase service label under
    `D` (for example `herdr.example.com`). The resolver's `suffix` is `D`;
    the local proxy strips `.D` and requires the service to be configured.
  - The publisher's virtual registrar hostname is `registrar.<D>` (one fixed
    label under the same `D`), intercepted by the publisher's local DNS to
    `127.0.0.1`.
  - `D` is operator configuration, not a hardcoded TLD. Documentation uses
    `<owned-domain>` as the placeholder for `D`.
- Keep DNS split-horizon and confined: public DNS publishes no A/AAAA records
  for `<service>.<D>` or `registrar.<D>`; only the ACME DNS-01
  `_acme-challenge.<D>` TXT records are public. Resolver local DNS on device C
  answers `<service>.<D>` with its configured answer IP; publisher local DNS
  on device A answers only `registrar.<D>`.
- Use publicly trusted TLS certificates from a standard ACME CA obtained via
  DNS-01 for `*.<D>` (covering every single-label directory name and
  `registrar.<D>` without inbound HTTP challenges or a public port). Clients
  and browsers verify against normal system roots, so device C and device A
  need no local CA and no client trust-store install.
  - When implemented, the resolver local proxy terminates client TLS for
    `https://<service>.<D>` with that certificate, then dials the current
    `https` endpoint lease with normal endpoint-hostname verification,
    replacing decision 0151's raw passthrough for directory-name TLS. Plain
    HTTP forwarding stays unchanged.
  - When the publisher's registrar listener is served over HTTPS, it presents
    `registrar.<D>` from the same wildcard certificate; plain HTTP registrar
    interception stays local-development only.
  - Certificate and private-key material is an operator-provisioned secret
    outside the repo (config-referenced file, mode 0600, never logged or
    printed). A missing, malformed or expired certificate fails closed by
    refusing TLS instead of serving a mismatched or self-signed certificate.
- `.dir` and unowned names such as `domain-register.com` remain local
  development placeholders only: they can work over plain HTTP or a local CA,
  but they are not the supported production TLS namespace.

## Scope

This task records the naming and trust decision only. It does not implement
ACME DNS-01 automation, certificate distribution/loading, or resolver-proxy
TLS termination; those follow in separate implementation tasks. Current
behavior stays as in decisions 0151/0152/0153 (local proxy raw passthrough
for TLS to `https` endpoints, resolver `suffix` configurable, registrar
hostname configurable). The stable directory name contract across lease
switches is unchanged: clients keep using `<service>.<D>` while endpoint
leases rotate.

## Rationale

Browsers and apps treat `https://<directory-name>` as the identity the user
sees; that name must not change when the ephemeral endpoint lease rotates.
Owning one parent domain lets both local-DNS names (directory name and
registrar hostname) be ordinary public-DNS-shaped names that still resolve
only through the agents' local DNS. DNS-01 is the ACME challenge that works
for names that are never publicly routed, and one wildcard certificate covers
all directory names and the registrar label. Public roots avoid installing
and rotating a private CA in every client trust store.

## Alternatives rejected

- `.dir` with a local CA installed on every device C/A: requires trust-store
  installation per browser/OS/client, varies by platform, and adds a private
  CA and leaf-certificate lifecycle; kept only as a dev fallback rather than
  the production identity.
- Literal unowned `domain-register.com`: cannot obtain a publicly trusted
  certificate; only plain HTTP or a local CA on device A works.
- Using the rotating endpoint lease hostname as the TLS name: breaks the
  stable directory name for clients and exposes provider hostnames; the
  lease stays a data-plane detail behind the directory name.
- Public A/AAAA records for directory names or a public HTTP-01 listener on
  device A/C: both agents sit behind NAT and names resolve locally; publishing
  records or opening a port contradicts the local-DNS/control-plane design.

## Verification

Docs/decision-only change: `python3 scripts/wiki_lint.py`,
`python3 -I _tools/index.py docs/decisions`,
`python3 -I _tools/links.py`, `python3 scripts/use_case_svgs.py`, and
`python3 scripts/wiki_log_index.py --check`. No production code or behavior
changed in this PR; `no-test-required` applies.
