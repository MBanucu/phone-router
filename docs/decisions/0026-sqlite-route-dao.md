---
title: SQLite route DAO (T1.3.2)
description: "SqlDatabase port + RegistrySchema DDL; SqliteRouteDao CRUD; tests use sqlite3 CLI adapter."
status: accepted
date: 2026-12-18
tags: [registry, sqlite]
type: decision
---

# SQLite route DAO (T1.3.2)

Core stays Android-free via a small `core.sql.SqlDatabase` port (`execute`/`query` with named text columns) and `RegistrySchema` DDL; `SqliteRouteDao` lives in `core.registry` and maps `Route` fields to snake_case columns, storing enum wire values as text. Schema: `routes` table with `name` primary key and `public_path` UNIQUE, all columns NOT NULL. Android binds the port in `db.RegistryDatabase` (`registry.db`, version 1, no migration yet) and `db.AndroidSqlDatabase`. JVM tests use a test-only `SqliteCliDatabase` over the `sqlite3` CLI (present on the phone and CI) so CRUD tests hit real SQLite without a Java dependency.
