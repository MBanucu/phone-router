---
title: Resolve endpoint (T1.5.1)
description: "GET /_resolve/<service> returns endpoint JSON minus internals; unauthorized callers lose local candidates."
status: accepted
date: 2026-12-18
tags: [resolution, http]
type: decision
---

# Resolve endpoint (T1.5.1)

`core.resolution.ResolutionRoutes` serves `GET /_resolve/<service>` (query string ignored, other methods 405 with `Allow: GET`, blank/missing/nested service name 404, unknown service 404 `Not Found`). Authorized callers get JSON with `service`, `provider`, `endpoint`, `generation`, `issuedAt`, `expiresAt`, `health`, optional `fallback` and `candidates`; internal fields (`gadget`, `tunnelOwner`, `leaseExpiresAt`) are omitted. Authorization reuses the bearer token check: `BearerToken.from(request)` extracts `Authorization: Bearer <token>` and a `TokenVerifier` decides validity (same port and `settings` prefs hash `auth_token_hash` as T1.4.2). Unauthorized callers still get the endpoint shape but local candidates (`loopback`, `lan`, `hotspot`, `usb`, `overlay`, per `CandidateKind.isLocal()`) are removed; only `tunnel` and `proxy-fallback` remain. `RouterHandler(SqlDatabase)` defaults to a rejecting verifier (fail closed) and takes an optional `TokenVerifier`; `RouterService` passes the stored-hash check. T1.4.2 middleware still returns 401 before the handler when it is present.
