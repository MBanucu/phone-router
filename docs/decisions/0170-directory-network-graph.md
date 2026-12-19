---
title: "Directory network graph model and API (#386)"
description: "Android-free core.graph model with block and arrow kinds, directory-fact builder, ngrok quota mapping and read-only GET /_admin/graph endpoint behind the admin token guard."
status: accepted
date: 2026-12-19
tags: [graph, api, directory, admin, epic-12]
type: decision
---

# Directory network graph model and API (#386)

History: originally recorded as decision `0168`, which collided with
[Epic 14 QUIC data-plane design (#406)](0168-quic-data-plane-fallback.md) on
`main`; renumbered to `0170` when PR #419 was rebased so each decision has
one number.

Epic 12 (#385) adds an interactive directory-network block diagram in the
app. Issue #386 is the first task: it defines the Android-free graph model
and a read-only API that returns the graph as JSON. The app canvas (#387),
connection arrows (#388), detail pages (#389), live updates (#390) and
design/accessibility work (#391) stay separate follow-ups.

## Decision

- `core.graph` holds the model: `NetworkGraph` (`generatedAt`, `nodes`,
  `connections`), `GraphNode` (`id`, `kind`, `label`, `state`, `health`,
  optional `generation`, ordered `attributes`), `GraphConnection` (`id`,
  `kind`, `label`, `from`, `to`, `protocol`, `direction`, `state`,
  `health`, optional `generation`, ordered `attributes`, optional
  `quota`), and `GraphQuota` (`source`, `metrics`, optional `error`).
- Node kinds are `device`, `gadget`, `service`, `route`, `lease`,
  `provider` and `process`. Connection kinds are `agent`, `resolve`,
  `route`, `lease`, `tunnel`, `upstream` and `publish`. Direction is
  `forward` or `bidirectional`; state is `active`, `idle`, `connected`,
  `disconnected`, `expired` or `unknown`; health reuses `EndpointHealth`.
- The model fails closed on blank ids or labels, missing required values,
  duplicate node/connection ids, duplicate attribute names, connections that
  point at missing nodes, self-loops and negative numbers. JSON output is
  deterministic and omits absent optional fields (`generation`, `quota`,
  quota `error`).
- `NetworkGraphBuilder` is a pure assembler over directory facts: routes,
  current endpoints, gadgets, published names, managed services, provider
  observations (capabilities plus combined registered health), agent
  presence and the ngrok quota. It emits one `device:phone` directory block
  always, gadget blocks (`connected`/`disconnected` with presence, otherwise
  `active`/`idle`), route blocks (`active`/`idle` from route status), service
  blocks, one lease block per current endpoint, provider blocks only for
  concrete providers referenced by routes or endpoints, and process blocks
  for route upstreams and managed services. Endpoint generation and health
  flow onto the service, lease, route, resolve, lease-arrow, tunnel-arrow
  and upstream-arrow values where they apply. An empty directory produces
  only the phone directory block and no arrows.
- `GraphQuota.fromNgrokMeter` maps `NgrokQuotaMeter` to the provider-neutral
  quota model: account readings contribute `http_requests`, `bytes_out` and
  `tcp_connections`; local counts contribute `http_requests` and `bytes_out`
  against the monthly limits; the source label is the lower-case meter
  source; a fetch error is carried as the optional error text. The builder
  attaches the ngrok quota only to `tunnel` arrows whose provider is
  `ngrok-direct`.
- `GET /_admin/graph` returns the graph JSON with status 200 and
  `application/json; charset=utf-8`. Other methods return 405 with
  `Allow: GET`; other paths return 404. The endpoint sits behind the
  existing `/_admin` directory token guard like the other admin APIs.
  `RouterHandler` dispatches the path and exposes `wireGraphQuota` so
  `RouterService` can supply the live ngrok quota monitor.
- `SqlitePublishedNameDao.findAll()` lists published names in name order so
  the graph includes every declaration.

## Rationale

A single Android-free graph model lets the app canvas, arrow rendering,
detail pages and live event wiring later share one contract without parsing
the database again. Deriving blocks and arrows only from directory facts
keeps the graph honest: absent endpoints, expired leases and disconnected
gadgets show their real state instead of invented topology. Putting the API
behind `/_admin` keeps tokens and the graph out of the public directory
surface.

## Consequences

- The graph is a read-only snapshot built on each request from the current
  registry rows; live push updates are follow-up #390.
- `/_admin/graph` reports no secrets: gadget token hashes and bearer tokens
  never appear; gadget nodes carry only `host` and a redacted `token`
  active/none value.
- The builder does not reject duplicate facts from storage; duplicates in
  caller-supplied inputs fail closed.

## Verification

Red: `./test.sh --fast --only graph` failed to compile the new
`NetworkGraphModelTest`, `NetworkGraphBuilderTest` and `GraphEndpointTest`
because the `core.graph` classes did not exist; `RouterHandlerTest` gained a
failing `/_admin/graph` dispatch case and `SqlitePublishedNameDaoTest` gained
a failing `findAll` case. Green: the five focused test classes pass, and
`./test.sh` passes with the full suite; `architecture_check.py`,
`format.sh --check`, wiki lint and the decision index check pass.

## Alternatives rejected

- Building the graph inside the Android UI layer from existing snapshots:
  it would duplicate endpoint/provider/lease joins and block future API
  consumers.
- Returning raw registry tables from the API: the client would have to
  derive blocks, arrows, states and quota every time.
- Adding a graph database or persisted graph store: the directory registry
  is already the source of truth and small enough to assemble per request.
