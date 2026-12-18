---
title: CandidateSource SPI, built-in shortcut sources and merge ranking (#195)
description: "Local shortcut candidates come from pluggable CandidateSource plugins (interface, agent, mDNS, Tailscale, USB, static config) that publish TTL offers; a registry, merge strategy and publisher dedupe, rank and withdraw them without touching resolution."
status: accepted
date: 2026-12-18
tags: [shortcut, candidate, spi, registry, ranking]
type: decision
---

# CandidateSource SPI, built-in shortcut sources and merge ranking (#195)

History: originally recorded as decision `0072` (duplicate number shared with [External ngrok agent path (T3.3.2)](0072-external-ngrok-agent.md)); renumbered to `0108` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.shortcut.CandidateSource` is the local-shortcut source SPI: `kind()` returns a `CandidateSourceKind` (`interface`, `agent`, `mdns`, `tailscale`, `usb`, `static`), `capabilities()` returns `CandidateSourceCapabilities {kinds, description}`, and `collect(CandidateRequest {service, port}, now)` returns `SourceCandidate {kind, address, ttl}` offers. An empty offer list withdraws that source's candidates for the service. `CandidateSourceRegistry` stores sources by kind, rejects null/duplicate sources and missing capabilities, resolves `find`/`require`, lists by wire value and renders `CandidateSourceCapabilityTable` markdown (`| Source | Kinds | Description |`).

Built-in sources: `InterfaceCandidateSource` publishes hotspot (`swlan*`, `ap*`, `softap*`, `hotspot*`) and LAN (`wlan*`, `eth*`, `en*`) addresses from injected `NetworkAddresses` (production `NetworkAddresses.system()` enumerates `NetworkInterface`s, skipping loopback/link-local) as `<host>:<port>` (bracketed IPv6); `UsbCandidateSource` publishes `rndis*`/`usb*` interfaces as USB; `AgentCandidateSource` stores local candidates registered per service (`register`/`withdraw`), computing remaining TTL and dropping expired ones; `StaticCandidateSource` publishes configured per-service entries; `MdnsCandidateSource` publishes LAN shortcuts from injected mDNS hostnames; `TailscaleCandidateSource` publishes overlay shortcuts from injected addresses, with `TailscaleCliAddresses` wrapping `tailscale ip -4` (missing binary/nonzero/timeout yield no overlay candidates).

`CandidateMergeStrategy.merge` drops expired candidates (`expiresAt <= now`), dedupes by kind+address keeping the longest expiry, ranks by `CandidateRanking` (loopback, hotspot, LAN, USB, overlay, tunnel, proxy-fallback), then address and kind wire value for determinism. `CandidatePublisher` holds published candidates per source and service: `refresh`/`refreshAll` collect from sources and replace that source's set as `now + ttl`, `publish` accepts offers directly (empty withdraws), `withdraw`/`withdrawAll` remove them, and `candidates(service, now)` returns the merged ranked list. Resolution still reads candidates stored on the endpoint; wiring the publisher into endpoint publishing/events is the following M4.1 tasks (#76-#78, #82).

Alternatives: letting each source write directly into endpoint rows (rejected: resolution and TTL/withdraw/event rules would duplicate per source); a single hardcoded candidate list (rejected: Tailscale/WireGuard/Bluetooth PAN and future sources need to plug in without touching resolve); ranking by source order (rejected: probe order is a property of path kind, not of which plugin discovered it); persisting published candidates in SQLite now (rejected for this SPI task: the publisher is in-memory until endpoint publication lands with #77).
