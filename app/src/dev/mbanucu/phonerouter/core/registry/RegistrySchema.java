package dev.mbanucu.phonerouter.core.registry;

import java.util.List;

/** SQLite schema for the registry tables. */
public final class RegistrySchema {
  public static final String ROUTES_TABLE = "routes";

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
              + "notes TEXT NOT NULL)");

  private RegistrySchema() {}
}
