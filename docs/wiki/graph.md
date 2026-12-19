# Directory network graph

Epic 12 (#385) adds an interactive block diagram of the running directory
network in the app. Issue #386 defines the Android-free graph model and its
read-only API in
[decision 0170](../decisions/0170-directory-network-graph.md); the app
canvas (#387), connection arrows (#388), detail pages (#389), live updates
(#390) and design/accessibility work (#391) are follow-ups.

## Model

`core.graph` holds `NetworkGraph` (`generatedAt`, `nodes`, `connections`),
`GraphNode` (stable id, kind, label, state, health, optional generation,
ordered named attributes), `GraphConnection` (stable id, kind, label, from,
to, protocol, direction, state, health, optional generation, ordered named
attributes, optional quota) and `GraphQuota` (source, named used/limit
metrics, optional error). Validation fails closed on blank ids or labels,
missing required values, duplicate node/connection ids, duplicate attribute
names, connections to missing nodes, self-loops and negative values. JSON is
deterministic and omits absent optional fields.

## Blocks

Node kinds are `device`, `gadget`, `service`, `route`, `lease`, `provider`
and `process`. `NetworkGraphBuilder` builds them from directory facts only:
the always-present `device:phone` directory block; gadget blocks from the
gadgets table, endpoint owners and published-name owners; route blocks from
configured routes; service blocks from route names, endpoint services,
published names and managed services; one lease block per current endpoint;
provider blocks only for concrete providers referenced by a route or an
endpoint; and process blocks for route upstreams and phone-managed services.
State is `active`, `idle`, `connected`, `disconnected`, `expired` or
`unknown`; health reuses `EndpointHealth`.

## Arrows

Connection kinds are `agent`, `resolve`, `route`, `lease`, `tunnel`,
`upstream` and `publish`. Agent control arrows run from gadget to directory
device (`wss`, bidirectional, connected state from agent presence and last
seen time). Resolve arrows run from the directory device to a service
(`http`), route arrows from a route to its service, lease arrows from a
service to its current lease, tunnel arrows from a lease to its provider,
upstream arrows from a service to its process, and publish arrows from the
publishing gadget to the published service. Endpoint generation and health
appear where they apply. The ngrok quota meter is mapped to `GraphQuota`
and attached to `tunnel` arrows for `ngrok-direct`.

## API

`GET /_admin/graph` returns the graph JSON with status 200 and
`application/json; charset=utf-8`; other methods return 405 with
`Allow: GET` and other paths 404. It sits behind the existing `/_admin`
directory token guard. `RouterHandler` wires the path and exposes
`wireGraphQuota`; `RouterService` supplies the live ngrok quota monitor.
`SqlitePublishedNameDao.findAll()` lists published names in name order for
the graph. An empty directory returns only the phone directory block and no
arrows.
