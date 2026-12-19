---
title: "On-demand lease protocol message contract (#337)"
description: "Freeze the on-demand lease request/response/error JSON frames over /_agent as a checked JSON Schema 2020-12 contract with guide and Go/Java contract tests against production codecs."
status: accepted
date: 2026-12-19
tags: [agent, go, java, lease, on-demand, protocol, schema, epic-10]
type: decision
---

# On-demand lease protocol message contract (#337)

History: recorded as decision `0160` after rebasing onto main where #332 added
decision `0156` (on-demand endpoint lease), #331 added decision `0157`
(directory-owned lease control), #339 added decision `0158` (TLS naming)
and #338 added decision `0159` (resolver probe and failure repeat).

## Decision

- Add `docs/on-demand-lease-protocol.schema.json` as the machine-readable JSON
  Schema 2020-12 contract for the three exact JSON text frames on the
  authenticated `/_agent` socket: `lease.request` (`type`, `requestId`,
  `service`, `deadline`), `lease.response` (`type`, `requestId`, `service`,
  `provider`, `endpoint`, `generation`, `expiresAt`) and `lease.error` (`type`,
  `requestId`, `service`, `code`, `reason`). Every definition sets
  `additionalProperties: false`, documents required fields, string bounds and
  printable patterns, concrete provider enum, positive integer bounds, and
  `x-limits` (`maxIdentifierBytes` 256, `maxServiceBytes` 253,
  `maxCodeBytes` 64, `maxReasonBytes` 256, min generation/deadline/expiresAt
  1) plus one example of each message. Add the human guide
  `docs/on-demand-lease-protocol.md` covering direction, envelope, validation,
  correlation/deadline lifecycle, fail-closed behavior and related issues.
- Name the production limits as shared constants so contract tests compare
  against live code instead of duplicating numbers: Go `agent/client` uses
  `maxLeaseIdentifierBytes`/`maxLeaseServiceBytes`/`maxLeaseCodeBytes`/
  `maxLeaseReasonBytes` in lease id, request service bound and error encoding;
  Java `LeaseWireValidation` exposes the same package-private bounds and
  `OnDemandLeaseError` uses them. The frozen service bound (253 bytes) is now
  checked explicitly in Go `parseLeaseRequest` before exact service validation.
- Gate drift with tests on both sides of the wire:
  - Go `agent/client/lease_messages_internal_test.go` checks exact
    encode/parse, rejects malformed fields/types/unknown fields/trailing data,
    loads the schema document and validates its `$schema`, definitions,
    `additionalProperties: false`, `x-limits` against production constants and
    all examples through production codecs
    (`TestLeaseProtocolSchemaContractMatchesProduction`). Go
    `lease_protocol_live_test.go` drives a live WSS client tunnel through
    `lease.request` -> `lease.response` for a running endpoint and `lease.error`
    (`not_found`, past deadline) over the production reader/writer path.
  - Java `OnDemandLeaseProtocolTest` covers exact wire round trips, malformed
    field rejection, broker matching/error/foreign-service/late/close behavior,
    a live `AgentEndpoint` WebSocket round trip through
    `AgentService.leases()`, and malformed reply close 1002. Java
    `OnDemandLeaseProtocolSchemaTest` checks the schema document's required
    definitions, field sets, constants/`x-limits` and examples against
    production records.

## Rationale

The on-demand lease messages were implemented in #332 (decision 0156) with
the wire shape spread across prose, Go structs and Java records. Epic #327
needs one authoritative, machine-readable message contract for resolver
probing and the A/B/C end-to-end smoke (#338/#341) and a fail-closed check
that Java and Go stay in agreement on field names, bounds and examples. A
JSON Schema 2020-12 document needs no runtime dependency and matches the
registrar API contract approach from #336 (decision 0155). Naming production
bounds once and validating examples through production codecs catches drift
without freezing implementation internals.

## Scope boundary

This freezes and tests the on-demand lease wire message layer only. It does
not change directory resolution/broker behavior (#332, decision 0156),
directory-owned lease state/control (#331, decision 0157), resolver probe
reporting/failure repeat (#338), TLS naming (#339), stream migration (#340)
or end-to-end smoke (#341). The Go service bound check is a fail-closed
boundary tightening; valid messages behave as before.

## Verification

Red: test commit `82cc3d6` before implementation (on pre-#332 main) failed
with Go compile errors for missing `leaseRequest`/`encodeLeaseResponse`/
`encodeLeaseError` and `maxLeaseIdentifierBytes`, missing
`docs/on-demand-lease-protocol.schema.json`, and Java `javac` errors for
missing `OnDemandLease*`, `OnDemandLeaseBroker` and
`LeaseWireValidation.MAX_*`. Green: focused Go `go test ./client -run
'TestLease|TestRunAnswersLease'` passes all five tests; focused Java
`./test.sh --fast --only 'OnDemandLeaseProtocol*'` passes both classes. Full
gates are recorded in the PR body (Go gofmt/vet/test, full Java `./test.sh`
with coverage, format, architecture, use-case SVG, ci wiring, verify-ci-gates,
wiki lint/links/log-index).

## Alternatives rejected

- Leaving the protocol as prose in decision 0156 and wiki pages: no
  machine-readable bounds/examples and no cross-language drift check.
- Adding a JSON Schema validation dependency: the Go module keeps
  `coder/websocket` as its only dependency and Java has zero external
  dependencies; contract tests use direct schema/example assertions instead.
- Duplicating the schema bounds as literals only in tests: drifts silently
  from production; shared production constants keep one source of truth.
- Moving the message records into a new shared package: would duplicate the
  production #332/#331 protocol layer for no behavior change; tests exercise
  the existing live codecs instead.
