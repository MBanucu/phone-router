---
title: LAN directory served on hotspot/Wi-Fi/USB addresses (T4.2.2) with Secure session cookie
description: "The directory stays on loopback and adds dynamic per-address HTTP listeners on up hotspot/Wi-Fi/USB private addresses, with unchanged shared auth rules, no wildcard bind, and Secure session cookies so plain LAN HTTP fails closed."
status: accepted
date: 2026-12-18
tags: [shortcut, directory, lan, http, security, auth]
type: decision
---

# LAN directory served on hotspot/Wi-Fi/USB addresses (T4.2.2, #81)

History: number `0081` was also used by [Fail-closed CI gates and deterministic verifiers (#221)](0111-fail-closed-ci-gates.md), recorded alongside this decision; that record was renumbered to `0111` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

The directory base listener remains on `127.0.0.1:<port>`. `ServerSettings.BindMode`
still parses `loopback`, `lan` and `hotspot` for stored-preference compatibility, but
none of them maps to `0.0.0.0` anymore: every mode reports the loopback address, and
LAN access comes only from explicit per-address listeners. A client on the phone
hotspot reaches `http://<hotspot-ip>:<port>/` while the base listener stays on
loopback.

`core.shortcut.LanDirectoryServer` serves the directory `HttpServer.Handler` on
enumerated up hotspot/Wi-Fi/USB addresses. Each `tick()` reconciles one `HttpServer`
per allowed address on the directory port: addresses come from `InterfaceEnumerator`
(cellular and other unclassified interfaces are skipped by kind) and must pass
`BindAddressPolicy` (private IPv4 10/8, 172.16/12, 192.168/16, 100.64/10, IPv6
ULA/site-local). Wildcard, loopback, link-local, multicast, hostname, public and
cellular addresses are refused and logged once per transition. Interface
enumeration failure closes every LAN listener (fail closed). A bind failure logs
once per address, retries on a later tick, and never falls back to a wildcard bind.
`LanDirectoryConfig` validates the port (1..65535), handler and log at the boundary.
`close()` stops every LAN listener and is idempotent. To make unbind fail closed,
`HttpServer.close()` also joins its accept thread (bounded 1 s) after closing the
server socket, so the blocked accept releases the socket before `tick()`/`close()`
returns instead of leaving a short window where a new connection can still be
accepted.

Auth rules are unchanged because every listener, loopback included, uses the same
handler instance: `TokenAuth` (`/_admin` bearer) -> `LoginPage` (`/_login`) ->
`BrowserAuth` (public routes or session cookie, same 404 for unauthenticated or
unknown paths) -> `RouterHandler`. Sharing the instance also shares `SessionStore`
and `FailedAuthThrottle`, so session validity and global/per-identity failed-auth
throttling cover LAN and loopback peers together. Unauthenticated callers learn
nothing (404), admin requests without a valid bearer get 401 and throttle to 429,
repeated failed logins throttle to 429, and a valid login still succeeds while the
failure buckets are exhausted.

Plain HTTP on LAN is sniffable by any peer on the same network, so session cookies
and bearer tokens sent over it can be read. The session cookie always carries
`HttpOnly; Secure; SameSite=Lax` (the #220 hardening); a conforming browser will
not store or send that `Secure` cookie back over plain HTTP on a LAN address, so
LAN browser login fails closed instead of leaving a reusable session token in
cleartext traffic. Loopback browsers treat `http://127.0.0.1` as trustworthy and
keep the cookie, so the local login path and loopback-terminated tunnel path are
unchanged. Bearer tokens are unchanged per the issue scope and remain sniffable on
LAN; operators should treat the local network as trusted for unauthenticated or
public directory reads and use the HTTPS tunnel for authenticated browser or admin
access. No TLS termination is added on LAN in this task (self-signed certificate
and trust management are out of scope).

Wiring: `RouterHandler.lanDirectory(InterfaceEnumerator, LanDirectoryConfig)` builds
the server; `RouterService` builds the shared directory handler chain once, starts
the loopback `HttpServer`, creates `LanDirectoryServer` for the same port/handler,
ticks it on the existing 1 s rotation thread after the LAN forwarder tick, and
closes it on shutdown. Tests: `LanDirectoryServerTest` toggles a fake hotspot
interface (reachable when up, connection refused when off, public/cellular refused,
enumeration failure closes, bind failure retries, close stops), `LanDirectoryWiringTest`
drives the production factory and full auth chain on the tick path, `LoginPageTest`
asserts the `Secure` session cookie, `ServerSettingsTest`
asserts no bind mode uses the wildcard, and `scripts/verify-lan-directory.sh` curls
`/_health`, `/_admin/routes` (401) and an unknown path (404) via the phone's private
address, checks public-address refusal, then shows the port closed after hotspot off
and reachable again after hotspot on.

Alternatives: keeping a `0.0.0.0` bind for `lan`/`hotspot` modes was rejected because
it exposes the directory on cellular/public interfaces; forwarding LAN clients to
the loopback listener with NAT/redirect rules was rejected because it still needs a
LAN-facing socket and hides the bound address; adding TLS on LAN was rejected for
this task because of certificate provisioning and browser trust; giving LAN
listeners separate auth state was rejected because failed-auth throttling and
sessions must be coherent across all directory surfaces; disabling LAN browser
login by refusing sessions outright was rejected in favor of the `Secure` cookie
attribute, which fails closed in browsers without a special-case refusal path.
