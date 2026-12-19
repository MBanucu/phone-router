package dev.mbanucu.phonerouter.db;

import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import java.util.List;

/** Guards the additive published_names table needed by the v8 database upgrade. */
public final class RegistryDatabaseSchemaTest {
  public static void main(String[] args) {
    List<String> statements = RegistrySchema.CREATE_STATEMENTS;
    boolean publishedNames =
        statements.stream()
            .anyMatch(statement ->
                statement.contains("CREATE TABLE IF NOT EXISTS published_names")
                    && statement.contains("name TEXT PRIMARY KEY NOT NULL")
                    && statement.contains("origin TEXT NOT NULL")
                    && statement.contains("gadget TEXT NOT NULL")
                    && statement.contains("generation INTEGER NOT NULL")
                    && statement.contains("expires_at INTEGER NOT NULL")
                    && statement.contains("updated_at INTEGER NOT NULL"));
    if (!publishedNames) {
      throw new AssertionError("published_names schema statement is missing or incomplete");
    }
    if (!statements.stream()
        .allMatch(statement -> statement.startsWith("CREATE TABLE IF NOT EXISTS"))) {
      throw new AssertionError("schema statements must stay additive/IF NOT EXISTS");
    }
    System.out.println("PASS RegistryDatabaseSchemaTest");
  }
}
