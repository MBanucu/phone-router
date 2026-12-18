---
title: Tunnel provider wiring, protocol-aware registry, rotation safety and process hardening (#218)
description: "Register every built-in tunnel runner in production, key the registry by provider and protocol, probe TCP endpoints, isolate and back off rotation failures with atomic cleanup, detect direct process exit and kill descendants, pin SSH known_hosts app-privately, and renew running tunnel leases."
status: accepted
date: 2026-12-18
tags: [tunnel, supervisor, rotation, failover, process, ssh, registry]
type: decision
---

# Tunnel provider wiring, protocol-aware registry, rotation safety and process hardening (#218)

History: originally recorded as decision `0078` (duplicate number shared with [Publish shortcut candidates into endpoint records (T4.1.2)](0078-endpoint-candidate-publication.md)); renumbered to `0109` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

- **Production wiring.** `core.tunnel.BuiltInTunnelProviders.registry(knownHostsFile)` registers
  Cloudflared, Pinggy HTTP+TCP, localhost.run, Serveo, Tailscale serve HTTP+TCP and zrok through
  plugin factories. `RouterService` builds that registry with the app-private
  `getFilesDir()/ssh/known_hosts` path, so failover and rotation are live in production.
- **Protocol-aware registry and selection.** `TunnelProviderRegistry` keys plugins by
  `(provider id, transport protocol)`, exposes `find(id, protocol)` / `create(id, protocol)`,
  keeps `providers()` as one prototype per id and adds `protocolVariants()`. Pinggy and Tailscale
  instances report only their own protocol in capabilities; selector and supervisor resolve the
  variant for the service constraint protocol. Selector health reads the latest created plugin
  instance for the variant instead of the idle prototype; `ProviderQuota` remains an injected port
  (production supplies all-available until quota limits are defined).
- **TCP health.** `HttpTunnelHealthProbe` keeps its HTTP GET gate for http(s) and opens a TCP socket
  for `tcp://host:port` endpoints with the same timeout/retry loop; `RegistryValidation` accepts
  `tcp://host:port` endpoint/fallback/candidate addresses.
- **Rotation and supervisor locking.** `TunnelRotationLoop.rotateDue` catches one service's
  failure, records exponential backoff (5 s initial, doubling, 5 min cap) and continues with the
  other due services. `rotate` starts/probes the replacement outside the supervisor monitor,
  then commits track-retiring, handover flip and promote under the monitor with the old
  plugin/generation identity fenced against stop/failover; any failure stops the acquired plugin
  and untracks retiring state. The supervisor monitor guards only short state transitions and
  endpoint flips, never plugin start, startup wait, health probe or stop; failover also runs its
  start/probe outside it. `tick` renews a running no-fixed-lifetime tunnel's fabricated 24 h
  lease/expiry near half-life through `SqliteEndpointDao.renewSupervisedLease` while the plugin is
  healthy and the generation matches.
- **Process lifecycle.** `ProcessRunner` reads output on a daemon reader thread while supervision
  waits for direct process exit, so a descendant holding the pipe open cannot hide death; after a
  short drain timeout it closes the stream. Parser exceptions on one line are ignored and cannot
  kill supervision. `stop()` kills descendants before the direct process. `FAILED` clears the
  endpoint.
- **SSH hardening.** `PinggyRunner` is deduplicated onto synchronized `SshTunnelRunner`. All SSH
  runners pass `ExitOnForwardFailure=yes`, `StrictHostKeyChecking=accept-new`,
  `UserKnownHostsFile=<app-private path>`, `GlobalKnownHostsFile=/dev/null` and
  `ServerAliveInterval=30`. `PinggyOutputParser` ignores overflowing or out-of-range ports without
  throwing.

Alternatives: keeping the registry keyed by provider id and fixing protocol at the factory
(rejected: Pinggy/Tailscale have distinct HTTP and TCP processes, so a TCP constraint would spawn
an HTTP tunnel); a second composite health probe class (rejected: one probe already owns
timeout/retry semantics and `HttpTunnelHealthProbe` is referenced by existing wiring and tests);
holding the supervisor monitor across startup and health probes (rejected: a 30 s provider stall
would block rotation, failover and admin operations for every service); killing only the direct
process on stop (rejected: shell wrappers and grandchildren survive and hold the pipe); keeping
`StrictHostKeyChecking=accept-new` against the default user known_hosts (rejected: host-key
pinning must stay inside the app-private files directory and ignore system keys); letting the
rotation loop throw out of `rotateDue` (rejected: one bad service starved every later service);
renewing fixed-lifetime provider expiry (rejected: it would mask a real provider deadline instead
of rotating/failing over before it).
