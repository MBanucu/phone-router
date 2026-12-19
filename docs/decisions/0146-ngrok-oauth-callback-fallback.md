---
title: Ngrok OAuth loopback callback fallback and visible status (#315)
description: "Prefer the registered loopback callback port 18787 for ngrok OAuth, fall back to an OS-assigned loopback port when it is occupied, bind the actual redirect URI through discovery/authorization/token exchange, and keep a token-free failed status plus stage logcat lines visible in Settings."
status: accepted
date: 2026-12-19
tags: [ngrok, oauth, pkce, loopback, settings, diagnostics]
type: decision
---

# Ngrok OAuth loopback callback fallback and visible status (#315)

History: renumbered from 0145 to 0146 after #312 claimed 0145 on main.

Follow-up to [0141](0141-ngrok-mcp-oauth.md): the client metadata document,
discovery and PKCE flow stay unchanged; only callback-port selection and
failure visibility change.

## Context

On 2026-12-19 tapping Connect ngrok OAuth in Settings produced no browser, no
persistent status change, no visible error and no OAuth logcat lines. Live
debugging confirmed the discovery endpoints, jsDelivr Client ID Metadata
Document (`application/json`, matching `client_id`/redirect) and ngrok
authorize endpoint all worked. The failure was the loopback callback bind:
port `18787` was already occupied on the phone (an `adb forward tcp:18787
tcp:8787` listener shares the device network namespace), so `start()` threw
`BindException` before opening the browser. `MainActivity` only showed a
short Toast and returned the status text to "not connected".

## Decision

- `NgrokOAuthFlow` still prefers the fixed registered loopback port `18787`,
  but on `BindException` binds an OS-assigned loopback port (`127.0.0.1:0`)
  with the same `/oauth/callback` path. Live ngrok authorization accepts
  alternate `127.0.0.1` loopback ports on that path and rejects other
  hosts/paths, matching RFC 8252 loopback redirect behavior.
- `NgrokOAuthClient.beginAuthorization(callbackRedirectUri)` puts the actual
  callback server redirect URI in the authorization query and
  `PendingAuthorization`, and `completeAuthorization` validates the callback
  and token exchange against `pending.redirectUri()` rather than the
  configured default.
- `MainActivity` keeps a token-free `ngrokOAuthError` shown in Settings as
  `OAuth: failed - <detail>` until the next connect, success or revoke, using
  bounded `NgrokFailure.detail` sanitization. Pending/connected/error text
  refreshes live from the 1 s tick and immediate UI refresh.
- OAuth stages and failures are logged as `MainActivity: ngrok OAuth ...`
  (started, listener port, browser opened, callback completed, failed reason,
  revoke/clear) without authorization URLs, state, code or token values.

Alternatives rejected: leaving the fixed port and asking the user to free it
(silent one-tap failure, fragile on a shared device); changing to another
host/path or adding dynamic ports to the CIMD document (ngrok rejects other
hosts/paths and the fixed document remains valid); showing only a Toast
(disappears and leaves no durable error or logcat evidence).
