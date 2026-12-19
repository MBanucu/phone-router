---
title: "Live setup restore and adb route/domain CRUD (#321)"
description: "Shell-only adb commands create, update and delete routes and set the normalized public domain through shared RouteConflicts, RouterHandler and RouterService.saveDirectoryDomain paths with actor-tagged audit/change events; restores the #108 live phone setup and verifies the public domain."
status: accepted
date: 2026-12-19
tags: [adb, routes, domain, restore, ngrok, audit]
type: decision
---

# Live setup restore and adb route/domain CRUD (#321)

The #108 live phone setup was wiped by the debug install on 2026-12-19:
directory `:8787`, ngrok dev domain
`t-shirt-selected-stingily.ngrok-free.dev` forwarding to `:8787`, ttyd on
`:7684` with basic auth, gadget `phone-herdr`/Go agent (Pinggy) and route
`herdr` `/herdr -> http://127.0.0.1:7684` (`gateway-login`). OAuth was
reconnected later, so quota tokens must be preserved by a data-preserving
install. Restoring the route and domain through the UI was possible, but the
shell-only control surface had read-only `list-routes` and no domain setter.

## Decision

- `core.control.ShellControl` adds `create-route`, `update-route`,
  `delete-route` and `set-domain`, plus `status.domain` and `list-routes`
  `upstream`/`notes` fields. Route operations require the running directory
  (same as `list-routes`), accept a complete route JSON object in `--arg`
  parsed by `Route.fromJson` (fail closed on missing/unknown fields or invalid
  enums; `--extra route:s:` bindings reject colon-containing JSON/URLs), and
  delete by route name in `--arg`. `set-domain` works while stopped, accepts a host or URL, uses
  `ServerSettings.requiredDirectoryDomain` and returns the normalized lowercase
  host. Blank or malformed domain input, duplicate name/public-path, missing
  routes and unknown deletes fail closed with `ok=false` and no write.
- Route conflict checks move into shared `core.registry.RouteConflicts` used
  by `AdminRoutes`, `RouteEditorViewModel` and `RouterHandler` route CRUD,
  avoiding a third copy of the rules. `RouterService` exposes static
  `createRoute`/`updateRoute`/`deleteRoute` backed by the published
  `RouterHandler` DAO and `saveDirectoryDomain`/`directoryDomain` backed by
  the same SharedPreferences and `ServerSettings` validation as Settings.
  `ShellControlProvider` calls these with `ChangeActor.ADB`.
- `AppStateStore` records actor-tagged `create-route`/`update-route`/
  `delete-route` audit + Routes change events and `set-domain` audit + Settings
  change event; `AuditAction`/`AuditCategory` include the new actions. The UI
  route editor and Settings domain form delegate to the same shared
  persistence paths; adb changes reach open screens through the shared store.
- Live restore uses the existing authorized ngrok agent (never restarted or
  moved), keeps ttyd/sshd/herdr untouched, creates route `herdr` with
  `provider=termux`, `protocol=website`, `publicPath=/herdr`,
  `upstream=http://127.0.0.1:7684`, `auth=gateway-login`, `status=active`,
  `tunnelProvider=pinggy`, `resolution=redirect`, `tunnelOwner=service`,
  `updateMode=push-pull`, `handoverMode=ack-barrier`, `shortcutMode=auto`,
  sets the domain, creates gadget `phone-herdr` (`termux`) and writes the
  token to `~/.config/phone-router-agent-token` (mode 600) before starting
  the existing Go agent config (`~/.config/phone-router-agent.json`, Pinggy,
  local port `7684`).

## Verification

TDD red/green: `ShellControlTest`, `AppStateStoreTest`, `RouterHandlerTest`,
`ServerSettingsTest`, `AuditActionTest`, `SettingsViewModelTest`,
`AdbControlWiringTest`, updated `AdminRoutesTest`/`RouteEditorViewModelTest`
and full suite plus format/architecture/wiki checks. Live checks:
`curl https://t-shirt-selected-stingily.ngrok-free.dev/_health` 200 JSON,
unauthenticated `/herdr` 404, authenticated login redirect to the registered
Pinggy endpoint (ttyd basic auth 401), Status shows `OAUTH` quota, and a phone
Status screenshot saved under git-ignored `out/`. No secrets committed.

Alternatives rejected: setting SharedPreferences/DB by hand on the device
(not production-wired, no actor audit, breaks on app changes); adding a
separate adb-only route parser (duplicates route validation and conflicts);
requiring the UI for every restore (the shell surface exists precisely to
avoid UI automation and manual taps).
