package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite persistence for published directory names with ownership and generation fencing. */
public final class SqlitePublishedNameDao {
  private static final String COLUMNS = "name, origin, gadget, generation, expires_at, updated_at";
  private static final String INSERT =
      "INSERT INTO "
          + RegistrySchema.PUBLISHED_NAMES_TABLE
          + " ("
          + COLUMNS
          + ") VALUES (?, ?, ?, ?, ?, ?)";
  private static final String SELECT =
      "SELECT " + COLUMNS + " FROM " + RegistrySchema.PUBLISHED_NAMES_TABLE;
  private static final String UPDATE =
      "UPDATE "
          + RegistrySchema.PUBLISHED_NAMES_TABLE
          + " SET origin = ?, generation = ?, expires_at = ?, updated_at = ? WHERE name = ?";
  private static final String RENEW =
      "UPDATE "
          + RegistrySchema.PUBLISHED_NAMES_TABLE
          + " SET expires_at = ?, updated_at = ?"
          + " WHERE name = ? AND gadget = ? AND generation = ? AND expires_at > ?";
  private static final String DELETE =
      "DELETE FROM "
          + RegistrySchema.PUBLISHED_NAMES_TABLE
          + " WHERE name = ? AND gadget = ? AND generation = ?";
  private static final String DELETE_EXPIRED =
      "DELETE FROM " + RegistrySchema.PUBLISHED_NAMES_TABLE + " WHERE expires_at <= ?";

  private final SqlDatabase database;

  public SqlitePublishedNameDao(SqlDatabase database) {
    this.database = Objects.requireNonNull(database, "database");
  }

  public List<PublishedName> findAll() {
    return database.query(SELECT + " ORDER BY name", List.of()).stream()
        .map(SqlitePublishedNameDao::nameFrom)
        .toList();
  }

  public Optional<PublishedName> findByName(String name) {
    List<SqlRow> rows =
        database.query(
            SELECT + " WHERE name = ?", List.of(RegistryValidation.requireHostname(name, "name")));
    return rows.isEmpty() ? Optional.empty() : Optional.of(nameFrom(rows.get(0)));
  }

  public PublishedName register(
      String name, String origin, String gadget, long generation, long expiresAt, long now) {
    PublishedName candidate = new PublishedName(name, origin, gadget, generation, expiresAt, now);
    if (candidate.expiresAt() <= candidate.updatedAt()) {
      throw new IllegalArgumentException("expiresAt must be after now: " + expiresAt);
    }
    return database.transaction(() -> registerInTransaction(candidate));
  }

  private PublishedName registerInTransaction(PublishedName candidate) {
    Optional<PublishedName> existing = findByName(candidate.name());
    if (existing.isPresent() && existing.get().expiresAt() <= candidate.updatedAt()) {
      database.execute(
          "DELETE FROM " + RegistrySchema.PUBLISHED_NAMES_TABLE + " WHERE name = ?",
          List.of(candidate.name()));
      existing = Optional.empty();
    }
    if (existing.isEmpty()) {
      database.execute(INSERT, insertArguments(candidate));
      return candidate;
    }
    PublishedName stored = existing.get();
    if (!stored.gadget().equals(candidate.gadget())) {
      throw new OwnershipConflictException(
          candidate.name(), stored.generation(), stored.gadget(), candidate.gadget());
    }
    if (candidate.generation() < stored.generation()) {
      throw new StaleGenerationException(
          candidate.name(), candidate.generation(), stored.generation());
    }
    if (candidate.generation() == stored.generation()
        && !stored.origin().equals(candidate.origin())) {
      throw new IllegalArgumentException(
          "generation must advance when origin changes for " + candidate.name());
    }
    database.execute(
        UPDATE,
        List.of(
            candidate.origin(),
            Long.toString(candidate.generation()),
            Long.toString(candidate.expiresAt()),
            Long.toString(candidate.updatedAt()),
            candidate.name()));
    return candidate;
  }

  public Optional<PublishedName> renew(
      String name, String gadget, long generation, long expiresAt, long now) {
    String requiredName = RegistryValidation.requireHostname(name, "name");
    String requiredGadget = RegistryValidation.requireText(gadget, "gadget");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    RegistryValidation.requireNonNegative(now, "now");
    if (expiresAt <= now) {
      throw new IllegalArgumentException("expiresAt must be after now: " + expiresAt);
    }
    return database.transaction(() -> {
      Optional<PublishedName> existing = findByName(requiredName);
      if (existing.isEmpty() || existing.get().expiresAt() <= now) {
        return Optional.empty();
      }
      int changed =
          database.execute(
              RENEW,
              List.of(
                  Long.toString(expiresAt),
                  Long.toString(now),
                  requiredName,
                  requiredGadget,
                  Long.toString(generation),
                  Long.toString(now)));
      if (changed == 0) {
        return Optional.empty();
      }
      return Optional.of(
          new PublishedName(
              requiredName, existing.get().origin(), requiredGadget, generation, expiresAt, now));
    });
  }

  public boolean delete(String name, String gadget, long generation) {
    String requiredName = RegistryValidation.requireHostname(name, "name");
    String requiredGadget = RegistryValidation.requireText(gadget, "gadget");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    return database.execute(
            DELETE, List.of(requiredName, requiredGadget, Long.toString(generation)))
        > 0;
  }

  public int deleteExpired(long now) {
    RegistryValidation.requireNonNegative(now, "now");
    return database.execute(DELETE_EXPIRED, List.of(Long.toString(now)));
  }

  private static List<String> insertArguments(PublishedName name) {
    return List.of(
        name.name(),
        name.origin(),
        name.gadget(),
        Long.toString(name.generation()),
        Long.toString(name.expiresAt()),
        Long.toString(name.updatedAt()));
  }

  private static PublishedName nameFrom(SqlRow row) {
    return new PublishedName(
        row.text("name"),
        row.text("origin"),
        row.text("gadget"),
        Long.parseLong(row.text("generation")),
        Long.parseLong(row.text("expires_at")),
        Long.parseLong(row.text("updated_at")));
  }
}
