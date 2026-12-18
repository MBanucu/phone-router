---
title: Gadget revocation (T1.4.3)
description: "GadgetRevocation clears token hash and withdraws endpoints in one transaction; POST /_admin/gadgets/<name>/revoke."
status: accepted
date: 2026-12-18
tags: [auth, admin, registry]
type: decision
---

# Gadget revocation (T1.4.3)

`RegistrySchema` adds the `gadgets` table (`name` primary key, `provider`, `token_hash` stored as `''` when absent) and `SqliteGadgetDao` (`create`, `findByName`, `clearTokenHash`). `core.auth.GadgetRevocation.revoke(name)` runs in one transaction: it clears the stored token hash and deletes every endpoint owned by that gadget (`SqliteEndpointDao.withdrawByGadget`); an unknown gadget returns `Optional.empty`. Admin API `POST /_admin/gadgets/<name>/revoke` returns 200 with the revoked gadget JSON (tokenHash omitted), 404 when unknown, 405 with `Allow: POST` otherwise. `RegistryDatabase` goes to version 3 (additive `IF NOT EXISTS` upgrade). Withdrawing deletes the endpoint rows, so a later registration for the same service starts again at generation 1; acceptable now because the revoked token cannot re-authenticate, and a persistent generation counter can be added with lease expiry (T2.1.4) if needed. Shared admin response helpers (`core.admin.AdminResponses`) replace the third copy of the JSON and method-not-allowed builders in the admin handlers.
