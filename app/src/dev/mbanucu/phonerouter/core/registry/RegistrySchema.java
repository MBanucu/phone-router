package dev.mbanucu.phonerouter.core.registry;

import java.util.List;

/** SQLite schema for the registry tables. */
public final class RegistrySchema {
  public static final String ROUTES_TABLE = "routes";
  public static final String ENDPOINTS_TABLE = "endpoints";
  public static final String MANAGED_SERVICES_TABLE = "managed_services";
  public static final String GADGETS_TABLE = "gadgets";
  public static final String AUDIT_TABLE = "audit_log";
  public static final String EVENT_LOG_TABLE = "event_log";
  public static final String EVENT_LOG_FLOOR_TABLE = "event_log_floor";
  public static final String PUBLISHED_NAMES_TABLE = "published_names";

  public static final List<String> CREATE_STATEMENTS =
      List.of(
          "CREATE TABLE IF NOT EXISTS routes ("
              + "name TEXT PRIMARY KEY NOT NULL, "
              + "provider TEXT NOT NULL, "
              + "protocol TEXT NOT NULL, "
              + "public_path TEXT NOT NULL UNIQUE, "
              + "upstream TEXT NOT NULL, "
              + "auth TEXT NOT NULL, "
              + "status TEXT NOT NULL, "
              + "tunnel_provider TEXT NOT NULL, "
              + "resolution TEXT NOT NULL, "
              + "tunnel_owner TEXT NOT NULL, "
              + "update_mode TEXT NOT NULL, "
              + "handover_mode TEXT NOT NULL, "
              + "shortcut_mode TEXT NOT NULL, "
              + "notes TEXT NOT NULL)",
          "CREATE TABLE IF NOT EXISTS endpoints ("
              + "service TEXT PRIMARY KEY NOT NULL, "
              + "gadget TEXT NOT NULL, "
              + "provider TEXT NOT NULL, "
              + "tunnel_owner TEXT NOT NULL, "
              + "endpoint TEXT NOT NULL, "
              + "generation INTEGER NOT NULL, "
              + "issued_at INTEGER NOT NULL, "
              + "expires_at INTEGER NOT NULL, "
              + "health TEXT NOT NULL, "
              + "lease_expires_at INTEGER NOT NULL, "
              + "fallback TEXT NOT NULL, "
              + "candidates TEXT NOT NULL)",
          "CREATE TABLE IF NOT EXISTS managed_services ("
              + "service TEXT PRIMARY KEY NOT NULL, "
              + "local_port INTEGER NOT NULL, "
              + "strategy TEXT NOT NULL)",
          "CREATE TABLE IF NOT EXISTS gadgets ("
              + "name TEXT PRIMARY KEY NOT NULL, "
              + "provider TEXT NOT NULL, "
              + "token_hash TEXT NOT NULL)",
          "CREATE TABLE IF NOT EXISTS audit_log ("
              + "id INTEGER PRIMARY KEY, "
              + "occurred_at INTEGER NOT NULL, "
              + "action TEXT NOT NULL, "
              + "service TEXT NOT NULL, "
              + "actor TEXT NOT NULL, "
              + "generation INTEGER NOT NULL, "
              + "reason TEXT NOT NULL DEFAULT '')",
          "CREATE TABLE IF NOT EXISTS event_log ("
              + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
              + "occurred_at INTEGER NOT NULL, "
              + "event_type TEXT NOT NULL, "
              + "service TEXT NOT NULL, "
              + "generation INTEGER NOT NULL, "
              + "payload TEXT NOT NULL)",
          "CREATE TABLE IF NOT EXISTS event_log_floor ("
              + "service TEXT PRIMARY KEY NOT NULL, "
              + "generation INTEGER NOT NULL)",
          "CREATE TABLE IF NOT EXISTS published_names ("
              + "name TEXT PRIMARY KEY NOT NULL, "
              + "origin TEXT NOT NULL, "
              + "gadget TEXT NOT NULL, "
              + "generation INTEGER NOT NULL, "
              + "expires_at INTEGER NOT NULL, "
              + "updated_at INTEGER NOT NULL)");

  private RegistrySchema() {}
}
