---
title: Enforce shortcutMode across resolve, tunnel, forwarding, LAN and mDNS (#84)
description: "shortcutMode is enforced on every local and public surface: auto allows tunnel plus local shortcuts, local-only denies/stops tunnels and hides public endpoints while keeping local shortcuts, and never suppresses local candidates, forwarding, mDNS and LAN exposure."
status: accepted
date: 2026-12-18
tags: [shortcut, modes, resolution, tunnel, lan, security]
type: decision
---

# Enforce shortcutMode across every surface (#84)

History: number `0084` was also used by [Agent resolve lookup CLI (#94)](0113-agent-resolve-cli.md), recorded alongside this decision; that record was renumbered to `0113` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`ShortcutMode` is the single policy source: `allowsTunnel()` is true for `auto`
and `never`, and `allowsLocalExposure()` is true for `auto` and `local-only`.
Routes updated at runtime are read on the next 1 s tick/request; no cached mode
copy exists.

| Surface | auto | local-only | never |
| --- | --- | --- | --- |
| Tunnel start / failover / rotation | allowed | denied and running tunnel stopped | allowed |
| `/_resolve` public endpoint/fallback | shown | hidden; unauthorized callers get 404 | shown |
| `/_resolve` local candidates | authorized only | authorized only; public candidates filtered | hidden even from authorized callers |
| `/<service>` redirect | allowed for active redirect routes | 404 | allowed for active redirect routes |
| LAN forwarder | forwards active loopback routes/managed services | forwards active loopback routes/managed services | no targets, listeners stop |
| LAN directory | exposed | exposed | route 404 and omitted from route listing |
| mDNS candidate source / advertisement | published and advertised | published and advertised | not published; service advertisement withdrawn |
| Tunnel candidates | shown | filtered out | shown |

Resolution `never` removes local candidate kinds even from authorized callers;
`local-only` omits `endpoint`/`fallback` and non-local candidates and fails
closed (404) for unauthorized callers because no public lookup remains.
`CandidatePublicationLoop.tick` enforces modes before its sync throttle:
`TunnelSupervisor.stopDisallowedTunnels()` stops active tunnels whose route
forbids them (outside the loop lock), and
`EndpointCandidatePublisher.withdrawLocalExposure` withdraws every source offer
and every stored local candidate on `never` routes, while leaving
tunnel/proxy-fallback candidates. `TunnelSupervisor` checks the mode on `start`,
`restart`, `failover` and
rotation acquisition so a tunnel cannot start under `local-only`. `RouterHandler.
tick` also runs the stop sweep before rotation. `ShortcutForwardTargets`
derives targets from active routes (plus running managed services) and gates on
`allowsLocalExposure()`; `LanShortcutModeGuard` wraps only the LAN directory
handler, hiding `never` routes from `/_resolve/<service>`, `/<service>` and
`GET /_admin/routes` while loopback management stays complete.
`MdnsAdvertisementLoop` shares `ShortcutForwardTargets`, so `never` withdraws
the per-service DNS-SD record on the next tick and `local-only` stays
advertised. `RouterHandler` wires the route-mode lookup into
`ResolutionRoutes`, `TunnelSupervisor` and `CandidatePublicationLoop`; route
updates therefore take effect on the next tick or request.

Tests: `ShortcutModeTest` covers the full mode x surface matrix (resolve
authorized/unauthorized, redirect, tunnel start, forwarder, LAN listing/resolve,
mDNS candidates) and runtime flips `auto -> never` (all local candidates
withdrawn, forwarder stopped) and `auto -> local-only` (running tunnel stopped
and public endpoint withdrawn). `MdnsAdvertisementWiringTest` covers runtime
`auto -> never` service advertisement withdrawal and `local-only`
advertisement; `ResolutionRoutesTest`, `RedirectRoutesTest`,
`RegistryModelsTest` and `TunnelSupervisorTest` add per-package enforcement
coverage alongside the existing resolver/forwarder/LAN wiring tests.

Alternatives: filtering only in `ResolutionRoutes` was rejected because tunnels,
forwarding, LAN listeners and mDNS would still expose `local-only`/`never`
services; a cached per-service mode map was rejected because admin route updates
must take effect on the next tick; binding the forwarder only to registered
endpoints was rejected because `local-only` must forward from route config even
without a tunnel endpoint; a wildcard or separate LAN handler stack was rejected
because LAN directory auth must stay shared and loopback management must keep
seeing all routes.
