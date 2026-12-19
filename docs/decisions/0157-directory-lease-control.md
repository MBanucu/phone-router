---
title: "Directory-owned endpoint lease control and armed provider templates (#331)"
description: "The directory owns one endpoint lease state machine and provider template catalog on device B: admission arms providers/templates, registration and heartbeats drive lifecycle state, the 1 s tick schedules directory-controlled rotation, ACKs retire draining generations, and failures expire/revoke/shut down fail-closed while Go agents execute commands and report health."
status: accepted
date: 2026-12-19
tags: [lease, directory, agent, go, provider, rotation, state-machine, epic-10]
type: decision
---

# Directory-owned endpoint lease control and armed provider templates (#331)

## Decision

- Add Android-free `core.lease` on device B:
  - `LeaseState`/`LeaseStateMachine` model one generation as
    `started -> registered -> published -> probing -> active -> draining ->
    retired`, allow `probing -> retired` for a failed probe, and allow
    fail-closed terminal retirement from any live state (expiry, revoke,
    teardown, shutdown, probe failure). Skipped transitions and transitions
    out of `retired` are rejected.
  - `LeaseRecord` is the immutable per-generation record (service, gadget,
    provider/endpoint, health, provider order, timestamps, rotation deadline,
    directory-controlled flag).
  - `ProviderTemplate`/`LeaseProviderCatalog` hold the directory-side
    allowlisted argv templates for the built-in Go agent providers
    (`cloudflare-quick`, `pinggy` HTTP/TCP, `localhost-run`, `serveo`,
    `tailscale-serve`, `zrok`) with lifetimes from
    `ProviderLifetimeTable`. Templates render only validated `{port}` and
    `{knownHosts}` values, never a shell; unknown placeholders, control
    characters, blank tokens and invalid ports fail closed.
  - `LeaseController` owns lease policy/state: on manifest admission it
    selects the viable provider order through `ProviderSelector`, filters it
    through the catalog, records `STARTED`, and arms the admission lease with
    optional `providers`, `templates` and `directoryRotation` fields. The
    admission path without a selector/viable provider preserves the legacy
    lease shape. Registration validates gadget ownership, stale generations
    and armed providers before the registry flip; the existing register path
    drives `REGISTERED -> PUBLISHED -> PROBING -> ACTIVE` in one flow while
    probe-driven paths can retire a failed candidate. Heartbeats update health
    and lease expiry; reconnect reconciles without rotating unchanged
    endpoints.
  - `tick(now)` retires expired leases and schedules directory-controlled
    rotation once per due service (reservation + pending command prevent
    duplicate commands), sending `supervise` with the selected provider order
    only while the agent socket is connected. A newer generation drains the old
    one; the provider ACK retires draining generations, teardown/revoke ACKs
    retire all, and overdue commands, gadget revocation, handover retirement
    and directory shutdown retire state fail-closed. No network/command I/O
    happens under the controller lock.
- Wire Java production paths: `AgentService.admit`/`AgentSession.admit`,
  register validation/state recording, heartbeat state updates, command ACK
  handling, `AgentService.tick` controller sweep before command escalation
  and lease expiry, `AgentService.shutdown` called from `RouterService`
  stop, gadget revocation, and the `RouterHandler` handover retirement
  listener. The agent heartbeat accepted generation is translated only for
  the current endpoint generation the same gadget owns after a directory
  rotation, preserving stale/cross-gadget fencing.
- Go agent remains a thin executor: `TunnelLease` parses the optional strict
  `providers`/`templates`/`directoryRotation` admission fields;
  `agent/tunnel.Template` validates an armed template against the local
  allowlisted provider command before rendering it (arbitrary argv, wrong
  lifetime/protocol/provider or malformed tokens are terminal protocol
  errors) and `agent/client` uses the armed template/provider to spawn,
  uses armed providers for `rotate-now`, and disables local deadline rotation
  when the directory owns rotation while still sending heartbeats. Agents
  without armed fields keep legacy behavior.

## Scope boundary

Existing agent registrations publish candidates to resolvers and activate
immediately; resolver probe reporting, probe-failure repeat and the red
retry chain remain #338. On-demand lease requests for published names (#332,
decision 0156) are unchanged and still relay an endpoint URL without storing
it. The directory controller retains no published endpoint lease URL; its
state machine is in-memory control state for admitted agent services. TLS
naming (#339), migration (#340) and A/B/C end-to-end smoke (#341) remain
separate.

## Rationale

Keeping provider choice, rotation timing/order, generation fencing, ACK
handling and retirement in one directory state machine removes duplicated
agent policy while preserving the agents' security allowlist and keeping the
data plane direct. Arming provider templates lets the directory decide what
the publisher may start without accepting arbitrary argv from the network;
directory-controlled rotation removes the agent's local deadline race, while
heartbeats keep the lease alive and failures retire state instead of serving
stale endpoints.

## Alternatives rejected

- Keeping autonomous agent deadline rotation as the only policy: duplicates
  provider/lifetime logic and races directory handovers.
- Sending arbitrary argv from B accepted verbatim by the agent: would turn
  the control plane into remote command execution; templates must match the
  agent's local allowlist.
- Persisting lease state on the directory for published names: conflicts with
  the on-demand resolve contract (#332) and leaves stale URLs.
- Treating ACK/expiry only in the agent: a slow or revoked peer could keep a
  withdrawn generation serving; the directory now retires fail-closed and
  terminates live state.

## Verification

Red then green Java: `LeaseStateMachineTest`, `LeaseProviderCatalogTest`,
`LeaseControllerTest` (armed admission, lifecycle transitions, one rotation
command per due deadline, draining retirement on ACK, heartbeat/expiry,
cross-gadget/unarmed-provider fencing, escalation, revoke, shutdown and
fixed provider lifetime), `AgentLeaseWiringTest` (real `/_agent` socket,
admission fields, tick rotation, register/ACK/heartbeat/expiry/revoke and
shutdown through production paths), `LeaseControlRouterTest`,
`LeaseControlServiceWiringTest`, `JsonObjectTest`. Go red/green:
`agent/tunnel/template_test.go` (allowlist validation, rendering and bad
input) and `agent/client/armed_lease_test.go` (armed template execution,
directory-owned rotation disabled locally, malformed template rejected).
`./format.sh --check`, `./test.sh`, `go vet ./...`, `go test ./...`,
`gofmt -l .` and wiki lint green.
