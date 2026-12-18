---
title: Registry data classes (T1.3.1)
description: "Route/Endpoint/Candidate/Gadget records with zero-dep JSON in core.json, validated at boundaries."
status: accepted
date: 2026-12-18
tags: [registry, json]
type: decision
---

# Registry data classes (T1.3.1)

`core.registry` holds records `Route`, `Endpoint`, `Candidate`, `Gadget` and their enums, with wire values exactly as the BRIEF lists them (including `Provider.MUSE` → `"Muse"`). Serialization uses a small zero-dependency JSON reader/writer in `core.json` instead of `org.json`, so the codec also runs on the plain JVM in tests; records expose `toJson()`/`fromJson(String)` and omit absent optional fields (`fallback`, `tokenHash`). Timestamps (`issuedAt`, `expiresAt`, `leaseExpiresAt`, candidate `expiresAt`) are epoch milliseconds; candidate `ttl` is seconds. Choices the BRIEF left open: `EndpointHealth` is `healthy|unhealthy|unknown`; `Endpoint.fallback` is an optional previous endpoint address; `Gadget` is `{name, provider, tokenHash?}` (hash stays absent until M1.4); candidate kinds are `loopback|lan|hotspot|usb|overlay|tunnel|proxy-fallback`. Construction validates at the boundary: blank text, `publicPath` without leading `/`, `generation < 1`, `expiresAt <= issuedAt`, and unknown wire values fail fast with a clear message.
