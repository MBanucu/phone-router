---
title: Tunnel provider plugin SPI and capability descriptor (T3.1.0)
description: "Every tunnel provider implements one TunnelProviderPlugin SPI with a capability descriptor; a registry resolves providers by id and renders their capability table."
status: accepted
date: 2026-12-18
tags: [tunnel, provider, spi, registry]
type: decision
---

# Tunnel provider plugin SPI and capability descriptor (T3.1.0)

`core.tunnel.TunnelProviderPlugin` is the one SPI every tunnel provider implements: `id()` returns the concrete `TunnelProvider` id (never `AUTO`), `capabilities()` returns its `TunnelCapabilities`, `start(int localPort)` returns a `TunnelEndpoint`, `health()` returns the last `EndpointHealth`, and `stop()` releases the tunnel.

`core.tunnel.TunnelCapabilities` records what provider selection and the capability table need: supported transport protocols (`http`, `tcp`, `udp`), address shape (`public-url` or `host-port`), optional fixed `lifetime`, whether expiry is known, browser interstitial, auth modes (`none`, `ssh-key`, `account-token`), runner requirement (`embedded`, a named `binary`, or `ssh`) and quota notes. `expiryKnown` requires a lifetime; protocols and auth modes must be non-empty; quota notes and a binary command must not be blank. `TunnelEndpoint` is `{provider, address, expiresAt?}`, with a concrete provider id, non-blank address and positive expiry when present.

`core.tunnel.TunnelProviderRegistry` stores plugins by concrete id: registering `AUTO`, a null plugin/capabilities, or a duplicate id fails fast. `find` / `require` resolve a provider by id so services never hardcode a runner class; `providers()` lists registered plugins ordered by id wire value; `capabilityTable()` delegates to `core.tunnel.CapabilityTable`, which renders a markdown table from the registered capabilities descriptors.

Alternatives: returning the registry `Endpoint` record from `start` (rejected: it carries service, gadget, generation and lease fields the provider does not know); making the provider id a free string (rejected: the existing `TunnelProvider` wire enum already names every provider); embedding capability flags in each runner without a shared descriptor (rejected: selection and the capability table need to compare providers uniformly). Runners #60-#63 implement this SPI; provider selection #167 and the lifetime table #66 build on the descriptors.
