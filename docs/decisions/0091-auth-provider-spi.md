---
title: AuthProvider SPI, built-in bearer/login providers, unavailable stubs and per-surface selection (#198)
description: "Existing bearer tokens and directory login become AuthProvider built-ins behind a registry and ordered per-surface strategy, while mTLS, Tailscale identity and basic auth are capability-declared unavailable stubs that fail closed."
status: accepted
date: 2026-12-18
tags: [auth, spi, registry, strategy, security]
type: decision
---

# AuthProvider SPI, built-in bearer/login providers, unavailable stubs and per-surface selection (#198)

History: number `0091` was also used by [App service list UI from RouterService snapshot (#99)](0117-service-list-ui.md), recorded alongside this decision; that record was renumbered to `0117` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.auth.AuthProvider` is the authentication SPI: `kind()` returns an `AuthProviderKind`
(`basic`, `bearer`, `directory-login`, `mtls`, `tailscale-identity`), `capabilities()` returns
`AuthProviderCapabilities {available, interactive, description}`, `authenticate(AuthRequest
{surface, request})` returns an `AuthIdentity {provider, subject}` or empty, and
`rejection(AuthRequest)` reports why a provider cannot authenticate the request (empty when it can
attempt). `AuthIdentity` never carries the raw token; the bearer subject is `directory` or the
resolved gadget name, and directory login reports `session`. The default `rejection` returns
`unavailable` whenever `capabilities().available()` is false, and unavailable providers never
authenticate.

`AuthProviderRegistry` stores providers by kind, rejects null/duplicate providers and missing
capabilities, resolves `find`/`require`, lists providers ordered by wire value and renders
`AuthProviderCapabilityTable` markdown
(`| Provider | Available | Interactive | Description |`). `BuiltInAuthProviders.registry(
directoryTokens, gadgets, sessions)` registers all five built-ins. `BearerAuthProvider` wraps the
existing bearer extraction and per-surface checks: the directory verifier on `admin`, the gadget
lookup on `agent` and `events`, and gadget-then-directory identity on `resolve`; bearer credentials
are not accepted on the browser `directory` surface. `DirectoryLoginAuthProvider` wraps the existing
`SessionStore` cookie validation. `MtlsAuthProvider`, `TailscaleIdentityAuthProvider` and
`BasicAuthProvider` are capability-declared unavailable stubs: their `authenticate` always returns
empty and their `rejection` always returns `unavailable`, regardless of presented client-cert,
Tailscale-identity or basic-auth headers, so they cannot silently accept credentials.

`AuthStrategy {providers}` is the ordered provider chain for one surface and rejects empty,
duplicate or unknown lists. `AuthSelectionConfig {strategies}` maps every `AuthSurface`
(`admin`, `directory`, `agent`, `events`, `resolve`) to an `AuthStrategy`; missing surfaces fail
fast, JSON is `{"admin":["bearer"],"directory":["directory-login"],"agent":["bearer"],
"events":["bearer"],"resolve":["bearer","directory-login"]}`, and `withStrategy` replaces one
surface. `AuthProviderSelector` walks a surface strategy, skipping unavailable, unregistered or
capability-rejecting providers (including providers whose `rejection` throws or whose capabilities
are missing), and `authenticate` falls through providers in order on empty/exception results,
failing closed with empty when none authenticates. `AuthSelection {viableProviders, reason}`
reports the ordered viable list and reason such as `selected bearer; skipped mtls (unavailable)`.

Production wiring keeps existing behavior and throttling/privacy/ACL rules:
`RouterService` builds `BuiltInAuthProviders.registry(directoryVerifier, TokenGadgetLookup,
sessions)` and `AuthSelectionConfig.defaults()`, passes them to `RouterHandler`, and constructs
`BrowserAuth`/`TokenAuth` with the shared registry and config. `TokenAuth` checks the `admin`
strategy through the selector and still records failed attempts in `FailedAuthThrottle` (429 with
`Retry-After`) before returning the same opaque 401; `BrowserAuth` checks the `directory` strategy
and still returns the same 404 for unauthorized/non-public routes; `TokenEndpointAuthorizer` checks
the `resolve` strategy and still grants full local visibility only to the directory bearer, the
owning gadget bearer or a valid session. `RouterHandler` builds the resolve authorizer from the
injected registry/config and exposes `authProviders()`/`authSelectionConfig()`. `RouterHandler`
also checks the `agent` strategy for `/_agent` and the `events` strategy for `/_events`,
`/_events/sse` and `/_events/ticket` through the selector before dispatch; a strategy with no
viable provider returns an opaque 401, while the default bearer strategy leaves the existing
per-gadget endpoint checks (missing bearer 401 before upgrade, unknown gadget 1008 close,
per-service event ACL, session store and SSE revocation) unchanged. `LoginPage` still issues the
12 h session cookie with its existing validation and throttle. A config selecting only unavailable
stubs for a surface fails closed with the unchanged middleware rejection.

No mTLS, Tailscale identity header, or basic-auth implementation was added; those providers are
staged as unavailable capability declarations.

Alternatives: implementing mTLS/Tailscale/basic auth in this task (rejected: transport/trust
integration and client certificate provisioning are separate tasks; unavailable stubs declare the
gap and reject); accepting Tailscale or client-cert headers as trusted without verification
(rejected: silently trusting spoofable headers would bypass auth); changing the existing auth
middleware/verifiers to a new credential format (rejected: would risk throttling, privacy filtering
and per-gadget ACL regressions); one global provider order instead of per-surface strategies
(rejected: browsers, agents, admin and resolve callers present different credentials).
