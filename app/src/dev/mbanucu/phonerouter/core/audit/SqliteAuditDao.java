package dev.mbanucu.phonerouter.core.audit;

import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.List;
import java.util.Objects;

/** Append-only SQLite audit log. */
public final class SqliteAuditDao {
  private static final String INSERT =
      "INSERT INTO "
          + RegistrySchema.AUDIT_TABLE
          + " (occurred_at, action, service, actor, generation, reason)"
          + " VALUES (?, ?, ?, ?, ?, ?)";
  private static final String SELECT =
      "SELECT occurred_at, action, service, actor, generation, reason FROM "
          + RegistrySchema.AUDIT_TABLE
          + " ORDER BY id";

  private final SqlDatabase database;

  public SqliteAuditDao(SqlDatabase database) {
    this.database = Objects.requireNonNull(database, "database");
  }

  public AuditEntry record(AuditEntry entry) {
    Objects.requireNonNull(entry, "entry");
    database.execute(
        INSERT,
        List.of(
            Long.toString(entry.occurredAt()),
            entry.action().wireValue(),
            entry.service(),
            entry.actor(),
            Long.toString(entry.generation()),
            entry.reason()));
    return entry;
  }

  public List<AuditEntry> findAll() {
    return database.query(SELECT, List.of()).stream().map(SqliteAuditDao::entryFrom).toList();
  }

  private static AuditEntry entryFrom(SqlRow row) {
    return new AuditEntry(
        Long.parseLong(row.text("occurred_at")),
        AuditAction.fromWire(row.text("action")),
        row.text("service"),
        row.text("actor"),
        Long.parseLong(row.text("generation")),
        row.text("reason"));
  }
}
