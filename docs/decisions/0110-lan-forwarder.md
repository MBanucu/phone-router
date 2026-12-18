---
title: LAN shortcut TCP forwarder (T4.2.1)
description: "LanForwarder binds TCP listeners only on enumerated hotspot/Wi-Fi/USB private addresses, relays to loopback upstreams for authorized services, and follows interface state on the 1 s tick."
status: accepted
date: 2026-12-18
tags: [shortcut, forwarder, lan, tcp, security]
type: decision
---

# LAN shortcut TCP forwarder (T4.2.1)

History: originally recorded as decision `0079` (duplicate number shared with [Agent protocol, webhook and command wiring (#217)](0079-agent-wiring.md)); renumbered to `0110` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.shortcut.LanForwarder` exposes phone-local services on the hotspot/LAN address so a client on the same network reaches a service that listens only on loopback. Every listener is bound to one explicit interface address and service port, never to `0.0.0.0` or `::`. The listener relays raw TCP bytes to the service's loopback upstream (`127.0.0.1`, `::1` or `localhost`) on the same port. A laptop on the phone hotspot reaches `http://<hotspot-ip>:<port>/` while the phone service itself stays on `127.0.0.1:<port>`.

Bind addresses come from `InterfaceEnumerator` (hotspot, Wi-Fi, USB; cellular interfaces are skipped by kind) and pass `BindAddressPolicy`: only private IP literals in 10/8, 172.16/12, 192.168/16, 100.64/10 (CGNAT), IPv6 ULA `fc00::/7` or site-local are allowed. Wildcard, loopback, link-local, multicast, hostname and public addresses are refused and logged once per transition. Upstreams pass `LoopbackUpstream.parse`, which accepts only loopback literals or `localhost` with an explicit port; a non-loopback route upstream is never forwarded, closing the SSRF path. `CandidatePublicationLoop` now shares that parser for candidate port discovery instead of keeping its own copy.

Targets come from `ShortcutForwardTargets`: running phone-managed services (`TunnelSupervisor.activeServices` → `127.0.0.1:localPort`) and registered endpoints whose route is `active`, whose `shortcutMode` is not `never`, and whose upstream is loopback. Routes with `local-only` and `auto` forward; a route that is paused/draft or configured `never` does not. Managed services without a route row are allowed because the operator started them directly.

Lifecycle is reconciled on each `tick()`: new interface/service pairs bind, disappeared interfaces/services close their listeners, and existing listeners stay. Bind failures fail closed: the error is logged and retried on a later tick, with no fallback bind address and no crash of the service tick. `RouterService` creates the forwarder through `RouterHandler.localForwarder(InterfaceEnumerator, ForwarderLog)`, ticks it on the existing 1 s rotation thread after candidate publication, and closes it on shutdown (closing listeners and active sockets). Concurrency is bounded: a semaphore caps concurrent connections (`ForwarderConfig.maxConnections`, default 16), a fixed daemon worker pool has twice that many threads, and each socket has an idle read timeout (`DEFAULT_IDLE_TIMEOUT` 60 s) that closes both directions. Connections beyond the cap are closed immediately. Transition logs (`started`, `stopped`, `refused`, `bind failed`) go through `ForwarderLog`, wired to Android `Log` in production.

`LanForwarderTest` uses a real private local interface address and a fake interface catalog to toggle the hotspot: it checks byte relay to a loopback echo server, listener close on hotspot off, refusal of public/wildcard/cellular binds and non-loopback upstreams, bind-failure retry, idle timeout, shutdown, and enumeration failure fail-closed. `LanForwarderWiringTest` drives the same path through `RouterHandler.localForwarder` for a registered loopback route and a managed service started/deleted through `/_admin/services`, rejects `never`/paused/non-loopback routes, and `scripts/verify-lan-forwarder.sh` reaches a dummy loopback service through the phone's hotspot address and shows the port closed after the fake hotspot turns off.

Alternatives: binding to `0.0.0.0` was rejected because it exposes services on every interface including cellular/public; using a UDP or HTTP-only proxy was rejected because services are arbitrary TCP; a single shared wildcard listener dispatch by `Host` was rejected because it still binds a wildcard address; an unbounded thread-per-connection loop was rejected in favor of the semaphore and fixed worker pool; trusting candidate publication to skip remote upstreams was rejected because the forwarder still parses and enforces loopback itself.
