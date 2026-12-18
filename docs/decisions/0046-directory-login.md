---
title: Directory login (T1.4.4)
description: "GET/POST /_login issues a 12 h in-memory session cookie; browser guard hides protected routes and deep paths behind the same 404 unless public."
status: accepted
date: 2026-12-18
tags: [auth, http]
type: decision
---

# Directory login (T1.4.4)

History: number `0046` was also used by [Manifest admission and tunnel lease (T2.1.2)](0098-manifest-admission-lease.md), recorded alongside this decision; that record was renumbered to `0098` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.auth.LoginPage` serves `GET /_login` (HTML token form; `next` must be a safe local absolute path, otherwise `/`) and `POST /_login` (form field `token` checked by `TokenVerifier`; success `303 See Other` to `next` with `Set-Cookie: phone_router_session=...; Path=/; HttpOnly; SameSite=Lax; Max-Age=43200`; wrong or missing token `401` with the form and no cookie; malformed body `400`; other methods `405 Allow: GET, POST`).

`core.auth.SessionStore` keeps 32-byte random URL-safe tokens in memory with a 12 h default lifetime (clock injectable for tests), prunes expired entries on create, and rejects expired tokens; sessions reset on service restart.

`core.auth.BrowserAuth` guards the directory handler: it looks up the route auth mode by the first path segment so deep paths (`/herdr/docs` from T1.5.4) share the guard; `public` routes pass, unknown paths reach the handler (which returns 404), and every other route without a valid session cookie gets the same plain `404 Not Found` (query strings do not bypass it). `RouterService` composes `TokenAuth(LoginPage(BrowserAuth(RouterHandler)))` so bearer-protected paths keep their `401` and browser paths stay hidden until login. `HttpServer` names `303` as `See Other`.
