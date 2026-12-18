package dev.mbanucu.phonerouter.core.audit;

import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Append-only SQLite audit log with a bounded retention window and page reads. */
public final class SqliteAuditDao {
  public static final int DEFAULT_MAX_ENTRIES = 1000;
  private static final String INSERT =
      "INSERT INTO "
          + RegistrySchema.AUDIT_TABLE
          + " (occurred_at, action, service, actor, generation, reason)"
          + " VALUES (?, ?, ?, ?, ?, ?)";
  private static final String SELECT_COLUMNS =
      "SELECT occurred_at, action, service, actor, generation, reason FROM "
          + RegistrySchema.AUDIT_TABLE;
  private static final String SELECT = SELECT_COLUMNS + " ORDER BY id";
  private static final String SELECT_LATEST_FOR_ACTION_AND_SERVICE =
      SELECT_COLUMNS + " WHERE action = ? AND service = ? ORDER BY id DESC LIMIT 1";
  private static final String DELETE_EXCESS_PREFIX =
      "DELETE FROM "
          + RegistrySchema.AUDIT_TABLE
          + " WHERE id NOT IN (SELECT id FROM "
          + RegistrySchema.AUDIT_TABLE
          + " ORDER BY id DESC LIMIT ";

  private final SqlDatabase database;
  private final int maxEntries;
  private final String deleteExcess;

  public SqliteAuditDao(SqlDatabase database) {
    this(database, DEFAULT_MAX_ENTRIES);
  }

  public SqliteAuditDao(SqlDatabase database, int maxEntries) {
    this.database = Objects.requireNonNull(database, "database");
    if (maxEntries < 1) {
      throw new IllegalArgumentException("maxEntries must be at least 1: " + maxEntries);
    }
    this.maxEntries = maxEntries;
    this.deleteExcess = DELETE_EXCESS_PREFIX + maxEntries + ")";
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
    database.execute(deleteExcess, List.of());
    return entry;
  }

  public List<AuditEntry> findAll() {
    return findPage(maxEntries, 0);
  }

  /** Returns the newest audit entry for one action and service, if any. */
  public Optional<AuditEntry> findLatest(AuditAction action, String service) {
    Objects.requireNonNull(action, "action");
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    List<SqlRow> rows =
        database.query(
            SELECT_LATEST_FOR_ACTION_AND_SERVICE, List.of(action.wireValue(), service.strip()));
    return rows.isEmpty() ? Optional.empty() : Optional.of(entryFrom(rows.get(0)));
  }

  /** Returns one page in append order; newest entries remain at the tail. */
  public List<AuditEntry> findPage(int limit, int offset) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be at least 1: " + limit);
    }
    if (offset < 0) {
      throw new IllegalArgumentException("offset must not be negative: " + offset);
    }
    String sql = SELECT + " LIMIT " + limit + " OFFSET " + offset;
    return database.query(sql, List.of()).stream().map(SqliteAuditDao::entryFrom).toList();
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
