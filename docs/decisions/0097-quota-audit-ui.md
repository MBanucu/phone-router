---
title: Quota meter and paginated audit viewer/export (#102)
description: "Android-free core.ui view models render per-provider active tunnel usage with honest unknown quota limits, paginate the capped SQLite audit log, and export all audit entries as redacted JSON lines via share or app-specific file."
status: accepted
date: 2026-12-18
tags: [ui, android, audit, quotas]
type: decision
---

# Quota meter and paginated audit viewer/export (#102)

Android-free core behavior lives in `core.ui`:

- `ProviderQuotaEntry` holds one concrete provider id, its active endpoint
  count and an optional `TunnelCapabilities`; `ProviderQuotaSnapshot` sorts
  entries by provider id. `ProviderQuotaCatalog` joins
  `TunnelProviderRegistry.providerIds()` capability descriptors with current
  `SqliteEndpointDao.findAll()` counts. Providers seen on endpoints but not
  registered (for example `bore`) still appear with their usage and no
  capabilities.
- `ProviderQuotaViewModel` renders `provider`, `active: N`, `lifetime` from
  `TunnelCapabilities.lifetime` (`60m` -> `1h`, 10 min -> `10m`, else
  seconds) and `quota: unknown` with capability `quotaNotes` when registered.
  Numeric quota limits and remaining budget are reported as `unknown` because
  the capability descriptor carries descriptive quota terms only and
  `ProviderQuota` is a boolean selector port; no imaginary percentage is
  derived from notes. Empty snapshots render `No tunnel providers`.
- `AuditLogViewModel` pages `SqliteAuditDao.findPage(pageSize + 1, offset)`
  (default page size 50) to compute `hasNext` without changing the DAO,
  exposes `nextPage`/`previousPage`/`refresh`, and renders time (UTC ISO),
  action, service, actor, generation and optional reason with the
  `No audit entries yet` empty state.
- `AuditExport.format` emits one redacted JSON line per retained audit entry
  (all pages, capped at the DAO's 1000-row window). `ExportRedactor` replaces
  bearer values, `token`/`secret`/`password`/`authorization` assignments and
  long token-like runs with `[redacted-secret]`, and replaces local/private
  addresses (URLs, `host:port`, IPv4/IPv6, `localhost`, `.local`/`.lan`/
  `.internal`/`.home.arpa` names) with `[redacted-private-address]` using
  `AddressPrivacy`. Public hostnames and non-private documentation addresses
  are retained.

Android wiring:

- `RouterService` constructs `ProviderQuotaCatalog` beside `ServiceCatalog`
  from the same database and provider registry, refreshes the static
  `providerQuotaSnapshot()` on the existing 1 s rotation tick, and resets it
  to empty on query failure and stop/destroy; `MainActivity` polls it into
  `ProviderQuotaViewModel` and shows one `TextView`.
- `MainActivity` creates `AuditLogViewModel` from
  `registryDatabase.auditLog()` and hosts `AuditLogPanel`: Previous/Next/Refresh
  buttons, rendered entries and page number, plus "Share audit export"
  (`Intent.ACTION_SEND` text/plain chooser) and "Save audit export file"
  (`Files.writeString` to app-specific Documents, cache fallback) using only
  redacted `viewModel.exportText()`.

Tests: `ProviderQuotaViewModelTest`, `ProviderQuotaCatalogTest`,
`AuditLogViewModelTest`, `AuditExportTest` and `AuditUiWiringTest`.

Alternatives: showing a fabricated percentage or numeric quota from
`quotaNotes` (rejected: dishonest, notes are not machine-readable limits);
exporting raw actor addresses and reasons (rejected: shared files/text would
leak private LAN/CGNAT addresses and potential secrets beyond the admin
screen); fetching audit rows through the authenticated HTTP admin API
(rejected: would require a directory token in the Activity; local DAO matches
the admin JSON view without tokens); adding an AndroidX FileProvider or
storage permission (rejected: zero-dependency app and app-specific file plus
text share cover both paths).
