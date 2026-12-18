---
title: Gadgets list, detail, create flow and live presence (#272)
description: "Gadgets renders clickable tiles only with an Add gadget tile, a detail page holding connection/token, owned routes/endpoint and Copy/Audit/confirmed Revoke actions, a create flow with copy-once reveal, and live adb/agent presence sync."
status: accepted
date: 2026-12-18
tags: [ui, gadgets, tokens, adb, state]
type: decision
---

# Gadgets list, detail, create flow and live presence (#272)

Epic 8 (#268) splits the overloaded single page into depth-first screens. #272
turns the Gadgets destination into list, detail, create and reveal pages
driven by Android-free state while keeping directory token copy/rotation in
the Settings danger zone.

- `GadgetsPanel` hosts four pages driven by `core.ui.GadgetsNavigation` and
  `core.ui.GadgetsViewModel`:
  - List: clickable gadget tiles only (no row buttons), count/helper copy and
    the copy-once plaintext footnote. `Add gadget` is a sticky footer pinned
    above the bottom navigation while the tile list scrolls (hidden on
    detail/create/reveal, and page transitions reset the scroll to top). Each
    tile shows connection status (`connected`/`offline`/`revoked`), provider,
    masked token id and last seen.
  - Detail: back to Gadgets, status dot/header/pill, `Connection & token`
    card (Session, Snapshot, Token id, Token created, Default provider) and
    `Routes & endpoint` card listing endpoints owned by the gadget (route
    target plus endpoint/generation/health/expiry summary), Current endpoint,
    Generation, Endpoint expires and Health. Actions live only here: `Copy
    token id` copies the masked id (never a secret), `Audit entries` opens a
    dialog of the gadget's token and owned-service audit rows, and `Revoke
    gadget...` confirms via `AlertDialog` then revokes and returns to the
    list. `local-only` routes hide their public endpoint.
  - Create: back, Gadget name field with `Stable identity: routes register
    under this name.` helper, Default provider spinner and `Create token`.
    `GadgetCreateFormValidator` trims, rejects blank/control characters and
    caps names at 64 chars fail-closed before issuing.
  - Reveal: UI creation uses the shared store's one-time
    `revealedGadgetToken`; plaintext is shown once with `Copy token` and
    `Dismiss new token`, and dismissing/back clears it. adb creation never
    reveals in UI. No token is written to logs or files.
- Live state: `GadgetSummary` carries a non-secret masked token id derived
  from the stored hash suffix (`GadgetToken.displayId`, e.g.
  `pr_gad_...8f3a`) and token creation origin loaded from the existing
  audit log (`SqliteAuditDao.findLatest(CREATE_GADGET, gadget)` through
  `GadgetTokenOriginSource` in `TokenManagementViewModel`). `GadgetPresence`
  (connected + last seen) is added to `AppStateSnapshot`; `AgentEndpoint`
  and `AgentSession` record activity into `AgentService.recordActivity`/
  `lastSeen`, and `RouterService.refreshGadgetPresence` publishes it each
  1 s tick through `AppStateStore.updateGadgetPresence` (cleared on stop).
  `MainActivity` refreshes `GadgetsPanel` from the same snapshot on observe/
  resume/poll, so adb create/revoke and agent connect/disconnect update the
  open list/detail live.

Alternatives considered: keeping copy/revoke buttons on every list tile
(rejected by the approved design: list is pure navigation/scanning); showing
or exporting the full token hash as token id (rejected: masked suffix only);
adding token-origin columns to the gadget schema (rejected: the existing audit
log already records creator/time and avoids migration); fabricating session
heartbeat, handover ACK or health-probe timestamps (rejected: detail shows
real presence/endpoint state or honest `no session recorded`/`not recorded`
fallbacks); writing the plaintext reveal to a file or log (rejected: copy-once
in memory/clipboard only).

Tests: `GadgetsViewModelTest`, `GadgetsNavigationTest`,
`GadgetCreateFormValidatorTest`, `GadgetAuditEntriesTest`,
`GadgetsScreenWiringTest`, `TokenManagementViewModelTest`, updated
`NavShellWiringTest`/`TokenManagementWiringTest`. Supersedes the old flat
Gadgets screen from #270 while preserving #269/#266 adb parity and Settings
directory-token controls.
