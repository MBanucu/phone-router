---
title: "Directory-name resolution and Epic 10 publish-resolve-connect smoke (#341)"
description: "Resolver local DNS and local-proxy look up the full directory name at /_resolve while allowlisting configured services, and a deterministic loopback E2E smoke verifies publish, resolver DNS and proxied connect through an on-demand lease."
status: accepted
date: 2026-12-19
tags: [agent, resolver, local-proxy, directory, smoke, epic-10]
type: decision
---

# Directory-name resolution and Epic 10 publish-resolve-connect smoke (#341)

History: originally recorded as decision `0160`; renumbered to `0162` after
rebasing onto main where #337 claimed `0160`
([On-demand lease protocol message contract](0160-on-demand-lease-protocol-contract.md))
and #340 claimed `0161`
([Repackaging and stream migration](0161-repackaging-stream-migration.md)).

## Decision

- Resolver local DNS maps `<service>.<suffix>` to the full lowercase directory
  name (for example `site.dir`) for `GET /_resolve/<directory-name>`,
  validating the service prefix before lookup; its cache, generation/expiry
  fence, probe and failure repeat stay keyed by that full directory name. This
  supersedes the lookup-key wording of
  [decision 0152](0152-resolver-local-dns.md) while keeping its caching,
  probe and fail-closed behavior.
- `local-proxy` strips the optional `--suffix` only to check the configured
  service allowlist, then looks up the full normalized Host/SNI directory name
  (for example `site.dir`) at the directory and requires the returned lookup
  service to match that full name. This supersedes the lookup-key wording of
  [decision 0151](0151-go-agent-local-sni-host-proxy.md) while preserving its
  allowlist, probing, data path and fail-closed boundaries.
- Add the deterministic Epic 10 smoke
  `scripts/verify-publish-resolve-connect.sh` + driver
  `scripts/verify-publish-resolve-connect.py` + Java fixture
  `PublishResolveConnectVerify`, wired into the CI `verify` local shard and
  `scripts/ci_wiring_check.py`. On loopback it runs the real Java directory
  with SQLite and gadget token hash, a real Go publisher agent with virtual
  registrar DNS/API and an `onDemand` fake cloudflared service, the real Go
  resolver local DNS, and the real Go local-proxy with a loopback origin:
  registrar DNS intercepts `domain-register.dir` to `127.0.0.1` and refuses
  unrelated names; `POST /api/register` publishes `site.dir -> origin:host`
  to `/_publish`; a client DNS query for `site.dir` triggers the directory's
  on-demand lease request over the live `/_agent` socket and lazily spawns
  the fake tunnel; the resolver probes the lease and answers `127.0.0.1`;
  the local-proxy forwards the HTTP request with `Host: site.dir` to the
  loopback origin. The fixture rewrites only the returned lookup endpoint
  from the parsed fake public URL to the loopback origin to imitate the fake
  tunnel's data plane. Stages assert no endpoint lease is persisted, platform
  and tunnel processes stay alive as expected, registrar delete makes
  resolution 404, and publisher shutdown stops the tunnel process tree. No
  ngrok, public endpoint or domain move is involved.

## Rationale

Published names are full directory names (`<service>.<owned-domain>`), so
both resolver surfaces must ask the directory for that name; the configured
suffix or service label is only local configuration/allowlisting. Looking up
the stripped short name missed published names and let each unit test pass
against fake lookup keys. The E2E smoke exercises all three device roles and
their real protocol edges, making that integration contract explicit and
fail-closed in CI without opening a network path.

## Alternatives rejected

- Register the short service label at the registrar so the old stripped
  lookup works: contradicts the registrar API examples, published-name
  schema and use-case naming model.
- Store both short and full aliases in `published_names`: duplicates identity
  and ownership/fencing state for one name.
- Start a real public tunnel in the smoke: needs credentials/network, moves
  quota and makes CI nondeterministic; the fixture's endpoint rewrite models
  only the fake tunnel data path while all control-plane wiring stays real.

## Verification

Red: updated resolver/localproxy Go tests and the new smoke verifier failed
with `lookup service = "herdr", want herdr.dir`,
`local-proxy: resolve herdr: directory response service does not match the
requested service`, and `FAIL verify-publish-resolve-connect: resolve:
resolver DNS answer rcode=3 addresses=[], want A 127.0.0.1`. Green: targeted
Go tests pass, the smoke prints all `PASS stage=` lines and
`PASS verify-publish-resolve-connect`.
