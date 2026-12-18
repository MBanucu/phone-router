package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite-backed persistence for gadget identities and token hashes. */
public final class SqliteGadgetDao {
  private static final String COLUMNS = "name, provider, token_hash";
  private static final String INSERT =
      "INSERT INTO " + RegistrySchema.GADGETS_TABLE + " (" + COLUMNS + ") VALUES (?, ?, ?)";
  private static final String SELECT =
      "SELECT " + COLUMNS + " FROM " + RegistrySchema.GADGETS_TABLE;
  private static final String CLEAR_TOKEN_HASH =
      "UPDATE " + RegistrySchema.GADGETS_TABLE + " SET token_hash = ? WHERE name = ?";
  private static final String UPDATE_GADGET =
      "UPDATE " + RegistrySchema.GADGETS_TABLE + " SET provider = ?, token_hash = ? WHERE name = ?";
  private static final String ABSENT_TOKEN_HASH = "";

  private final SqlDatabase database;

  public SqliteGadgetDao(SqlDatabase database) {
    this.database = Objects.requireNonNull(database, "database");
  }

  public void create(Gadget gadget) {
    Objects.requireNonNull(gadget, "gadget");
    database.execute(
        INSERT,
        List.of(
            gadget.name(),
            gadget.provider().wireValue(),
            gadget.tokenHash().orElse(ABSENT_TOKEN_HASH)));
  }

  /** Inserts a new gadget or replaces the provider and token hash of an existing one. */
  public void save(Gadget gadget) {
    Objects.requireNonNull(gadget, "gadget");
    database.transaction(() -> {
      if (findByName(gadget.name()).isPresent()) {
        database.execute(
            UPDATE_GADGET,
            List.of(
                gadget.provider().wireValue(),
                gadget.tokenHash().orElse(ABSENT_TOKEN_HASH),
                gadget.name()));
      } else {
        create(gadget);
      }
      return null;
    });
  }

  public List<Gadget> findAll() {
    List<Gadget> gadgets = new ArrayList<>();
    for (SqlRow row : database.query(SELECT + " ORDER BY name", List.of())) {
      gadgets.add(gadgetFrom(row));
    }
    return List.copyOf(gadgets);
  }

  public Optional<Gadget> findByName(String name) {
    List<SqlRow> rows =
        database.query(
            SELECT + " WHERE name = ?", List.of(RegistryValidation.requireText(name, "name")));
    return rows.isEmpty() ? Optional.empty() : Optional.of(gadgetFrom(rows.get(0)));
  }

  public Optional<Gadget> findByTokenHash(String tokenHash) {
    List<SqlRow> rows =
        database.query(
            SELECT + " WHERE token_hash = ?",
            List.of(RegistryValidation.requireText(tokenHash, "tokenHash")));
    return rows.isEmpty() ? Optional.empty() : Optional.of(gadgetFrom(rows.get(0)));
  }

  /** Removes the stored token hash so the gadget cannot authenticate; false when no such gadget. */
  public boolean clearTokenHash(String name) {
    return database.execute(
            CLEAR_TOKEN_HASH,
            List.of(ABSENT_TOKEN_HASH, RegistryValidation.requireText(name, "name")))
        > 0;
  }

  private static Gadget gadgetFrom(SqlRow row) {
    String tokenHash = row.text("token_hash");
    return new Gadget(
        row.text("name"),
        Provider.fromWire(row.text("provider")),
        tokenHash.isEmpty() ? Optional.empty() : Optional.of(tokenHash));
  }
}
