---
title: Interactive ngrok MCP OAuth quota source (#297)
description: "OAuthQuotaSource now runs protected-resource and authorization-server discovery, PKCE S256 browser authorization through a fixed loopback callback, public-client token exchange with a hosted client metadata document, app-private access/refresh token storage and refresh, and revoke/clear without dashboard session cookies."
status: accepted
date: 2026-12-19
tags: [ngrok, quota, mcp, oauth, pkce, security, settings]
type: decision
---

# Interactive ngrok MCP OAuth quota source (#297)

History: renumbered from 0138 to 0140 after #274 and #303 claimed 0138/0139,
then from 0140 to 0141 after #306 claimed 0140 on main.

Follow-up to decision 0133/#294, where `OAuthQuotaSource` was a fail-closed
stub in the AUTO chain OAuth -> scoped PAT -> local counting. The ngrok MCP
server exposes `https://mcp.ngrok.com/mcp` with protected-resource metadata at
`/.well-known/oauth-protected-resource/mcp` and authorization server metadata
at `https://login.ngrok.com/.well-known/oauth-authorization-server`; the
authorization server supports public clients (`token_endpoint_auth_methods_supported`
`none`), PKCE S256, refresh-token rotation and Client ID Metadata Documents
(`client_id_metadata_document_supported: true`), with no dynamic registration
and no revocation endpoint advertised.

`core.ngrok.NgrokOAuthDiscovery` follows RFC 9728/8414 and OpenID discovery:
it reads the resource `WWW-Authenticate` `resource_metadata` URL when present,
falls back to path/root well-known URLs, validates the `resource` matches the
MCP endpoint and that the resource metadata advertises the required
`ngrok:usage:read` + `ngrok:limits:read` scopes, then tries OAuth
authorization-server metadata followed by OpenID metadata. It fails closed on
a wrong issuer, non-http(s) endpoints, missing `code`/`authorization_code`
support, missing PKCE `S256`, or a public-client-disallowing token auth method.

`core.ngrok.NgrokOAuthClient` is a public native client identified by a
Client ID Metadata Document hosted in this repo (served as `application/json`)
via jsDelivr at
`https://cdn.jsdelivr.net/gh/MBanucu/phone-router@main/config/ngrok-oauth-client.json`
(`client_name: phone-router`, `token_endpoint_auth_method: none`, fixed
loopback redirect `http://127.0.0.1:18787/oauth/callback`, authorization code
and refresh grants). Each authorization generates a 32-byte base64url PKCE
verifier/challenge (S256) and state, includes the RFC 8707 `resource`
indicator, opens the authorization URL in the browser, and validates the
callback path, exact redirect origin/port, constant-time state, duplicate
parameters, bounds and OAuth error responses before exchanging the code with
the `code_verifier` (no client secret). Token responses require bearer access
tokens, bounded positive `expires_in`, optional refresh token and scope;
tokens are never echoed in errors or logs. Refresh tokens rotate when the
server returns a new one; `invalid_grant`/`invalid_token` clears stored
credentials.

`core.ngrok.NgrokOAuthCallbackServer` binds only `127.0.0.1`, accepts one
bounded GET (`2 s` socket read, `16 KiB` request cap, exact callback path),
rejects other paths with 400 and keeps waiting until its deadline, and closes
idempotently. `core.ngrok.NgrokOAuthFlow` binds the callback before discovery,
fences against credential changes during the flow (a revoke/clear while a
flow is pending cannot be overwritten), and saves tokens only after the
callback exchange succeeds.

Tokens are stored app-privately in SharedPreferences
(`ngrok_oauth_access_token`, `ngrok_oauth_refresh_token`,
`ngrok_oauth_expires_at`, `ngrok_oauth_scope`) by Android
`NgrokOAuthTokenStore`; `core.ngrok.OAuthQuotaSource` projects stored tokens
into the existing `QuotaSource` SPI as `Kind.OAUTH`. It refreshes within 60 s
of expiry, refreshes once and retries on an MCP 401
(`NgrokMcpAuthException`), records the rotated tokens, rejects credentials
changed during refresh/fetch, clears tokens on rejected refresh, and never
resurrects tokens cleared while a refresh was in flight. Status keeps the
existing labeled `OAUTH`/`CACHED_OAUTH` source labels.

Revoke/clear in Settings calls the authorization server revocation endpoint
only when advertised, always clears stored tokens and the quota cache, and
records the redacted `set-ngrok-token` audit/change. ngrok currently
advertises no revocation endpoint, so its short-lived tokens (15 minutes,
week-long approval) are dropped locally and expire server-side. Settings adds
Connect ngrok OAuth and Revoke / clear OAuth buttons plus status text;
`RouterService` wires OAuth first in the source list and bumps a credential
generation on login/revoke/PAT changes so the next 1 s tick refreshes
immediately while auto-refresh rotates tokens without an extra fetch loop.

No dashboard session cookies are used or sent: the app only opens the ngrok
login authorization page in the browser and receives the loopback redirect;
OAuth HTTP calls use no Cookie header.

Alternatives considered: reading the ngrok dashboard's internal Connect RPC
with session cookies (rejected: fragile, requires dashboard credentials, and
forbidden by #294/#297), embedding a client secret (rejected: public native
app cannot keep secrets; PKCE + public client metadata is the MCP-native
flow), dynamic client registration (unavailable on ngrok), dynamic loopback
ports (rejected: the fixed CIMD document must list exact redirect URIs),
storing tokens in plain files (rejected: app-private SharedPreferences is the
existing credential store), treating a 401 as terminal (rejected: short-lived
access tokens need one refresh-and-retry).

Tests: `NgrokOAuthTest` (challenge and well-known discovery, issuer/resource/
PKCE/scope validation, PKCE authorization URL, callback state/error/duplicate
validation, token exchange/refresh/revoke, malformed token responses without
secret leaks, loopback callback server path/timeout, flow storage and
credential-change fencing), `NgrokOAuthServerTest` (real
`HttpsNgrokOAuthTransport` against a loopback fake authorization server, no
redirects/cookies), `QuotaSourceTest` (OAuth reading, expiry refresh, 401
retry, rejected-refresh clear, in-flight clear fencing, AUTO OAuth preference),
plus updated `NgrokMcpWiringTest` and `ServerSettingsTest`. Decisions 0133,
0135.
