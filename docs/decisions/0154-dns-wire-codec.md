---
title: "Shared bounded DNS wire codec (#335)"
description: "Extract the duplicated DNS wire parsing, response building, error replies, upstream validation and TCP framing into agent/dnswire and wire it into both the resolver local DNS server and the publisher registrar DNS interceptor."
status: accepted
date: 2026-12-19
tags: [agent, go, dns, resolver, registrar, architecture, epic-10]
type: decision
---

# Shared bounded DNS wire codec (#335)

## Decision

- Add the in-repo Go package `agent/dnswire` with the bounded DNS wire codec
  shared by the resolver local DNS mode (#329, decision 0152) and the
  publisher virtual registrar DNS interceptor (#328, decision 0153):
  - `ParseQuery` validates one question query: 12-byte header, QR clear,
    QDCOUNT exactly 1, name/label bounds (255-byte wire name including root,
    63-byte labels, at most 20 backward-only compression-pointer jumps with
    loop/out-of-bounds/header-target rejection), and rejects control/NUL
    bytes, `.` inside a label, unsupported label types and truncated
    questions. Labels preserve query case for response echo and logs.
  - `BuildResponse` encodes the canonical question and validated A/AAAA
    answers (4/16-byte RDATA, explicit unsupported type/rcode rejection) with
    per-caller `Authoritative`/`RecursionAvailable` flags, echoed opcode and
    RD bit, and a 4096-byte response cap. `BuildErrorResponse` emits a
    header-only error reply with the matching ID for short/malformed packets
    (nil for fewer than 2 bytes or an existing response packet).
  - `ValidateResponse` requires a matching ID, QR set, a valid bounded
    section layout (questions/records/data and no trailing bytes) before the
    resolver forwards an upstream reply.
  - `ReadTCPMessage`/`WriteTCPMessage` implement the 2-byte length-prefixed
    DNS-over-TCP framing bounded to 12..4096 bytes with short-read/write
    failure.
- Both production servers use the shared codec instead of private duplicate
  parsers/encoders: `agent/resolver/server.go` parses/validates/builds via
  `dnswire` (preserving its NOTIMP/NXDOMAIN/REFUSED/SERVFAIL, authoritative
  and RA behavior), and `agent/registrar/dns.go` intercepts UDP/TCP queries
  via `dnswire` (preserving A `127.0.0.1`, AAAA/other NODATA, unrelated
  REFUSED, malformed/control-label FORMERR, non-recursive flags and TCP
  framing). `agent/resolver/wire.go` is removed.
- No new dependency; `coder/websocket` remains the Go agent's only module
  dependency.

## Rationale

Epic #327 needs DNS wire handling in two Go agent roles, and the resolver and
registrar had grown separate question parsers, flag/rcode encoders, answer
writers and TCP framing with divergent bounds (for example a 256-byte wire
name accepted by the resolver parser and control/dot label bytes accepted by
the registrar). One fail-closed codec keeps the bounds and adversarial-input
rules identical on both local DNS surfaces and avoids a third copy when
resolver probe/failure-repeat work adds more DNS handling.

## Scope boundary

This is only the wire codec extraction and hardening. It does not change the
use-case flows, registrar HTTP API schema (#336), lease protocol messages
(#337), resolver probe/failure repeat (#338), TLS naming (#339), stream
migration (#340) or end-to-end smoke (#341).

## Verification

Red Go tests quoted before the implementation: `go test ./dnswire ./resolver
./registrar` failed on undefined `dnswire` API symbols, resolver
`TestServerRejectsOversizedNameWithFormErr` got SERVFAIL instead of FORMERR,
and registrar `TestDNSRejectsControlAndDotBytesInQuestionLabelFailClosed` got
REFUSED instead of FORMERR. Green after wiring: `gofmt -l .` clean,
`go vet ./...` clean, and `go test ./...` passed all packages including
`agent/dnswire` codec/adversarial/TCP-framing tests plus existing resolver,
registrar and CLI wiring tests.

## Alternatives rejected

- Keep per-server parsers: duplicates bounds/logic and lets the two DNS
  surfaces diverge again; production-wiring requires extracting shared
  lifecycle/parser logic.
- Add a DNS library dependency: violates the single-dependency rule for a
  small bounded query/response/forward subset.
- Accept compression pointers anywhere or any packet length: permits loops,
  dangling echoed questions and oversized-name ambiguity; queries are
  canonicalized and pointers must point backwards within bounds.
- Forward upstream responses on ID/QR alone: malformed/truncated responses
  would reach local clients; full structural validation fails closed as
  SERVFAIL.
