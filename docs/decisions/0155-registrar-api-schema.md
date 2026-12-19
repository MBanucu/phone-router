---
title: "Registrar API schema (#336)"
description: "Freeze the publisher virtual registrar HTTP API as a checked OpenAPI 3.1 contract and tighten media-type parsing to a single exact application/json header with optional utf-8 charset."
status: accepted
date: 2026-12-19
tags: [agent, go, registrar, api, schema, openapi, epic-10]
type: decision
---

# Registrar API schema (#336)

## Decision

- Add `docs/registrar-api.openapi.json` as the machine-readable contract for
  the publisher agent's virtual registrar API from #328 (decision 0153):
  OpenAPI 3.1.0 for the three `POST /api/register`, `/api/renew` and
  `/api/delete` operations, JSON Schema 2020-12 payload definitions for
  requests, declarations, delete results and errors, documented status codes,
  headers (`Host`, bearer auth, `Content-Type`, `Allow`, `WWW-Authenticate`,
  `Retry-After`), plus `x-limits` and `x-dns` metadata for the locked bounds
  (4096-byte body, 15 min default lease, 1024 active / 4096 recorded names,
  four failed auth guesses then 30 s throttle, 60 s DNS TTL) and the local DNS
  interception rules. Add `docs/registrar-api.md` as the human guide and link
  it from docs and the publish use case.
- Keep the production server as the behavior source and gate drift with Go
  tests: `agent/registrar/api_schema_test.go` loads the OpenAPI document,
  validates every request example against its schema, drives register, renew,
  delete and representative error statuses through the live `registrar.Server`
  HTTP path, validates production responses against the documented response
  schemas, and checks the documented `x-limits`/`x-dns` metadata matches the
  production constants. It also covers media-type rejection.
- Tighten request `Content-Type` parsing in `agent/registrar/server.go` to
  fail closed: exactly one `Content-Type` header, media type
  `application/json` (case-insensitive) parsed with `mime.ParseMediaType`, and
  only an optional `charset=utf-8` parameter. `application/jsonp`,
  `application/json-patch+json`, duplicate headers, unknown parameters and
  non-utf-8 charsets return `415`. This preserves the documented API behavior
  while closing the looser `strings.HasPrefix("application/json")` acceptance.

## Rationale

The registrar API was implemented before its contract was frozen, with the
wire shape spread across prose in the decision record and the server code.
Origin services and upcoming Epic #327 work (resolver probing, on-demand lease
messages, end-to-end smoke) need one authoritative schema and an executable
check that production still matches it. OpenAPI 3.1 describes the HTTP surface
(methods, headers, status codes) and embeds standard JSON Schema payloads
without adding a runtime dependency. The contract test drives the real server
over its bound HTTP listener instead of calling handlers directly, so routes,
Host checks, auth, status codes and response JSON are all verified together.

## Scope boundary

This formalizes the existing register/renew/delete registrar API and tightens
its media-type boundary only. It does not change registration semantics,
declarations to `/_publish`, DNS interception, resolver/local DNS (#329),
local proxy (#330), on-demand lease protocol messages (#337), resolver probe
and failure repeat (#338), TLS naming (#339), stream migration (#340) or the
end-to-end smoke (#341).

## Verification

Red Go tests (`cd agent && go test ./registrar`) quoted before the
implementation: `TestRegistrarRejectsNonJSONMediaTypes` failed with
`case 0 ("application/jsonp"): status = 201, want 415`, and
`TestRegistrarAPISchemaMatchesProduction` failed with
`read registrar API schema ../../docs/registrar-api.openapi.json: no such file
or directory`. Green after adding the OpenAPI document, guide and strict
media-type parser: `gofmt -l .` clean, `go vet ./...` clean and `go test ./...`
all packages pass; repo gates `python3 -I _tools/index.py docs/decisions`,
`python3 -I _tools/links.py`, `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`, `python3
scripts/use_case_svgs.py`, `./format.sh --check` and `./test.sh --fast
--parallel 4` pass.

## Alternatives rejected

- Updating the existing decision prose only: leaves no machine-readable
  contract and no test to catch drift between docs and the production server.
- Adding a JSON Schema validation library to the Go module: the project keeps
  `coder/websocket` as its only dependency; a small test-only validator covers
  the schema subset this document uses.
- Serving the schema at a new HTTP endpoint: origin services do not need
  runtime discovery, and it would add an unrequested surface to the
  Host/auth-gated local listener.
- Accepting any `application/json*` prefix as before: lets malformed or
  non-JSON media types through instead of failing closed at the boundary.
