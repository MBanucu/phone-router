---
title: Audit log (T1.5.5)
description: "Append-only audit_log table; flip records register atomically, resolve records resolve; GET /_admin/audit."
status: accepted
date: 2026-12-18
tags: [audit, registry]
type: decision
---

# Audit log (T1.5.5)

`RegistrySchema` adds the append-only `audit_log` table (`id`, `occurred_at` epoch ms, `action`, `service`, `actor`, `generation`); `RegistryDatabase` goes to version 3. `core.audit.AuditAction` uses wire values `resolve`, `redirect`, `register`; `AuditEntry` validates its fields (`generation` 0 is allowed when a lookup has no endpoint yet) and serializes to camelCase JSON (`occurredAt`, `action`, `service`, `actor`, `generation`). `SqliteAuditDao` appends rows and lists them in append order. `SqliteEndpointDao.flip` records a `register` row inside the same transaction, with the stored generation and the endpoint's gadget as actor, so registration is audited atomically; administrative `restore` stays unaudited. The resolve handler (T1.5.1) records a `resolve` row with the socket peer (`Request.remoteAddress`) as actor and the endpoint generation; the redirect handler (T1.5.3) records `redirect` entries through `SqliteAuditDao` with the request peer address as actor and the endpoint generation. `GET /_admin/audit` lists rows as a JSON array (405 for other methods) and is covered by the `/_admin` bearer token middleware from T1.4.2.
