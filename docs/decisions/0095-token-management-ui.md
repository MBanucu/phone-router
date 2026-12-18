---
title: Token management UI create/revoke gadgets and directory token display/rotate (#101)
description: "In-app token management lists gadgets without hashes, issues gadget tokens shown once with copy, revokes with confirmation and live-session termination, displays the provisioned directory token once and rotates it, and removes plaintext token logging."
status: accepted
date: 2026-12-18
tags: [ui, android, auth, tokens, security]
type: decision
---

# Token management UI create/revoke gadgets and directory token display/rotate (#101)

History: number `0095` was also used by [Wire HealthProbe SPI into tunnel health checks (#254)](0118-health-probe-wiring.md), recorded alongside this decision; that record was renumbered to `0118` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.auth.GadgetTokens` is the shared gadget token administration used by
both `AdminGadgets` (`POST /_admin/gadgets/<name>/revoke`) and the app UI.
It lists `core.registry.GadgetSummary {name, provider, tokenActive}` values
without token hashes, issues a fresh `GadgetToken` and returns
`IssuedGadgetToken {gadgetName, provider, token}` whose plaintext exists only
in the return value and whose `toString` redacts it; `SqliteGadgetDao.save`
inserts a new gadget or replaces an existing row's provider and token hash.
Re-issuing an active gadget token invokes the shared revocation commander
before the hash changes so the old token's live event subscriptions close.
`GadgetTokens.revoke` confirms the gadget exists, invokes the same commander
(closing event sockets and issuing agent revoke commands) and then runs
`GadgetRevocation` to clear the hash and withdraw endpoints atomically.
`GadgetRevocation`, `EventHub.revokeTokenHash` and the agent command path
are therefore identical for HTTP admin and UI revocation.

`core.ui.TokenManagementViewModel` is the Android-free UI state over
`GadgetTokens` and `DirectoryTokenProvisioner.TokenHashStore`. It refreshes
the gadget summaries, creates gadget tokens exposing the plaintext in
`TokenManagementView.revealedGadgetToken` until the user dismisses it or
revokes that gadget, revokes gadgets, and owns directory token display:
`provisionDirectoryTokenIfMissing` stores only the hash and keeps any newly
provisioned plaintext in memory for display until service stop,
`rotateDirectoryToken` generates a new token, replaces the hash and exposes
the new plaintext. A restart with an existing hash shows "hidden" until the
user rotates. `TokenManagementView` carries rendered text plus copyable
`directoryToken`/`revealedGadgetToken` optionals; hashes never appear in the
view. `DirectoryTokenProvisioner.rotate` is the pure hash-store operation.

Production wiring: `RouterHandler` constructs the shared `GadgetTokens` with
its event publisher/revocation commander and exposes `gadgetTokens()`;
`RouterService` builds `TokenManagementViewModel` during server startup,
publishes it through `tokenManagementViewModel()` and exposes static
`createGadgetToken`, `revokeGadgetToken`, `rotateDirectoryToken` and
`dismissRevealedGadgetToken` actions, refreshes displays on the 1 s tick and
clears the view model on stop. The previous `Log.i` plaintext directory-token
log line is removed; plaintext is never logged. `MainActivity` renders the
token section as a text view plus gadget name input, provider spinner,
create/revoke/copy/dismiss/rotate buttons, uses an `AlertDialog` confirmation
for revocation warning that endpoints and live sessions terminate, and copies
the currently shown secret through `ClipboardManager.setPrimaryClip`.

Tests: `GadgetTokensTest` (hash-only storage, redacted `toString`, sorted
hash-free summaries, reissue commander order, revoke withdrawal),
`SqliteGadgetDaoTest` (list/save), `AdminGadgetsTest` (HTTP delegation),
`GadgetTokensHandlerTest` (RouterHandler shared service closes a live
subscription), `DirectoryTokenProvisionerTest` (rotate invalidates the old
token), `TokenManagementViewModelTest` (create-once/dismiss, directory
provision-once/restart-hidden, rotate display/hash replacement, revoke view,
live subscription closure, no stdout/stderr plaintext) and
`TokenManagementWiringTest` (RouterService/MainActivity wiring, confirm,
clipboard, no plaintext token logging).

Alternatives: storing the directory token plaintext in SharedPreferences to
redisplay after restart (rejected: hash-at-rest is the security invariant;
rotate is the recovery path); showing a plaintext login form via an HTTP admin
endpoint from the Activity (rejected: requires a bearer token in the UI and
adds network auth to local management); listing token hashes (rejected: hash
exposure is unnecessary and was already forbidden by `Gadget.toJson`);
silently replacing an active gadget token (rejected: reissue revokes old live
sessions first and UI actions are explicit).
