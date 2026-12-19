---
title: "Directory name expiration set to one year (#403)"
description: "The publisher virtual registrar and directory publish default to a one-year (31536000 second) directory name lease, and the directory accepts declaration ttlSeconds from 1 to 31536000."
status: accepted
date: 2026-12-19
tags: [agent, go, registrar, publish, directory, ttl]
type: decision
---

# Directory name expiration set to one year (#403)

History: originally recorded as decision `0166` (duplicate number shared with [Local CA issuance for .dir certificates (#379)](0166-local-ca-issuance.md)); renumbered to `0167` when PR #415 was rebased onto `main` so each decision has one number.

Michael directed that directory name expiration be one year. This supersedes
the lease/TTL wording of
[publisher virtual registrar (#328)](0153-publisher-virtual-registrar.md) and
[registrar API schema (#336)](0155-registrar-api-schema.md) for the default
lease and the directory publish bound.

## Decision

- The Go publisher registrar default lease
  (`agent/registrar.DefaultLeaseDuration`) is one year: `365 * 24 * time.Hour`,
  which is 31536000 seconds. Register and renew declarations send
  `ttlSeconds: 31536000`, and the local registration expiry uses the same
  duration.
- `core.publish.PublishEndpoint` raises `MAX_TTL_SECONDS` from 86400 to
  31536000, so the directory accepts `/_publish` declaration `ttlSeconds` in
  `1..31536000` and rejects larger values with `400`.
- `docs/registrar-api.openapi.json` records `defaultLeaseSeconds: 31536000`
  and the one-year lease wording; `docs/registrar-api.md` describes the
  one-year default and the directory `ttlSeconds` bound. The wiki protocol,
  architecture and gadget-agent skill text use the same value.

## Rationale

A fifteen-minute registrar TTL lets a registered directory name expire when the
origin service does not run a renewal heartbeat, so `demo.dir` stopped
resolving. One year keeps published names working without periodic renewal and
matches the intended stable-name behavior.

## Consequences

- Expiry withdrawal and renew still work; an operator or origin may still call
  `/api/delete` or renew at any time.
- A registration created before this change keeps its old expiry until it is
  re-registered or renewed, which now extends it to one year.

## Verification

Red Go tests: `TestDefaultRegistrationUsesOneYearLease` (registrar declaration
for `demo.dir` had `TTLSeconds:900`) and
`TestRegistrarAPISchemaMatchesProduction` (`defaultLeaseSeconds:900`). Red
Java test: `PublishEndpointTest` rejected a 31536000 second register with
`400` (expected `200`).

Green: Go registrar and CLI tests pass with `ttlSeconds: 31536000` and
`demo.dir` expiry at `now + 365 days`; `PublishEndpointTest` accepts
31536000 and rejects 31536001. `gofmt`, `go vet`, `go test ./...`,
`./format.sh --check`, `./test.sh`, wiki lint and decision index checks pass.

## Alternatives rejected

- Leaving the registrar default at 15 minutes and only raising the directory
  maximum: published names would still expire unless every origin implements
  renewal heartbeats.
- One year with no upper bound: the directory should keep a fail-closed bound
  on caller-supplied `ttlSeconds`.
