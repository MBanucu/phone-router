---
title: Token auth middleware (T1.4.2)
description: "Bearer token required on /_admin, /_resolve, /_agent, /_events; 401 without valid token; hash in settings prefs."
status: accepted
date: 2026-12-18
tags: [auth, http]
type: decision
---

# Token auth middleware (T1.4.2)

`core.auth.TokenAuth` wraps the router handler and requires `Authorization: Bearer <token>` (scheme case-insensitive) on path prefixes `/_admin`, `/_resolve`, `/_agent`, `/_events` (the prefix itself or `/<rest>`; query strings ignored). Missing, malformed, or unknown tokens return `401 Unauthorized` with `WWW-Authenticate: Bearer` and the plain body `Unauthorized` without calling the delegate, so unauthenticated callers learn nothing about the route. `/_health` and paths outside those prefixes (future redirects and public routes) stay public. `core.auth.TokenVerifier` is the verification port; `RouterService` verifies the candidate with `GadgetToken.verify` against the SHA-256 hash stored in the `settings` SharedPreferences key `auth_token_hash` (`ServerSettings.AUTH_TOKEN_HASH_KEY`), and a missing or blank hash rejects all protected requests. Until the gadget token store and UI land, a hash is written on the debug device via `adb run-as` for smoke verification.
