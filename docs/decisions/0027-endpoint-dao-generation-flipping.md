---
title: Endpoint DAO + generation flipping (T1.3.3)
description: "endpoints table one row per service; flip assigns next generation in one transaction."
status: accepted
date: 2026-12-18
tags: [registry, sqlite, generation]
type: decision
---

# Endpoint DAO + generation flipping (T1.3.3)

`core.sql.SqlDatabase` gains `transaction(Supplier<T>)` (Android adapter uses `beginTransaction`/`setTransactionSuccessful`/`endTransaction`; the JVM test adapter keeps one sqlite3 CLI process alive for the transaction). `RegistrySchema` adds the `endpoints` table, one row per service (`service` primary key), storing `generation` and millisecond timestamps as INTEGER, enum wire values as text, `fallback` as text with `''` for absent, and `candidates` as a zero-dependency JSON array column. `SqliteEndpointDao` exposes `findByService` and `flip(Endpoint)`: `flip` runs in one transaction, assigns the next generation for the service (current + 1, or 1 for a new service; the proposal's generation is ignored) and inserts or updates the row. `RegistryDatabase` goes to version 2; `onUpgrade` re-runs the idempotent `IF NOT EXISTS` schema, and the adapter exposes `endpoints()`.
