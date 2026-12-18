package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite-backed persistence for phone-managed service configs. */
public final class SqliteManagedServiceDao {
  private static final String COLUMNS = "service, local_port, strategy";
  private static final String INSERT =
      "INSERT INTO "
          + RegistrySchema.MANAGED_SERVICES_TABLE
          + " ("
          + COLUMNS
          + ") VALUES (?, ?, ?)";
  private static final String SELECT =
      "SELECT " + COLUMNS + " FROM " + RegistrySchema.MANAGED_SERVICES_TABLE;
  private static final String UPDATE =
      "UPDATE "
          + RegistrySchema.MANAGED_SERVICES_TABLE
          + " SET local_port = ?, strategy = ? WHERE service = ?";
  private static final String DELETE =
      "DELETE FROM " + RegistrySchema.MANAGED_SERVICES_TABLE + " WHERE service = ?";

  private final SqlDatabase database;

  public SqliteManagedServiceDao(SqlDatabase database) {
    this.database = Objects.requireNonNull(database, "database");
  }

  public List<ManagedService> findAll() {
    return database.query(SELECT + " ORDER BY service", List.of()).stream()
        .map(SqliteManagedServiceDao::managedServiceFrom)
        .toList();
  }

  public Optional<ManagedService> findByService(String service) {
    List<SqlRow> rows =
        database.query(
            SELECT + " WHERE service = ?",
            List.of(RegistryValidation.requireText(service, "service")));
    return rows.isEmpty() ? Optional.empty() : Optional.of(managedServiceFrom(rows.get(0)));
  }

  public boolean create(ManagedService service) {
    Objects.requireNonNull(service, "service");
    return database.execute(INSERT, insertArguments(service)) > 0;
  }

  public boolean update(ManagedService service) {
    Objects.requireNonNull(service, "service");
    return database.execute(
            UPDATE,
            List.of(
                Integer.toString(service.localPort()),
                service.strategy().toJson(),
                service.service()))
        > 0;
  }

  public boolean delete(String service) {
    return database.execute(DELETE, List.of(RegistryValidation.requireText(service, "service")))
        > 0;
  }

  private static List<String> insertArguments(ManagedService service) {
    return List.of(
        service.service(), Integer.toString(service.localPort()), service.strategy().toJson());
  }

  private static ManagedService managedServiceFrom(SqlRow row) {
    return new ManagedService(
        row.text("service"),
        Integer.parseInt(row.text("local_port")),
        ProviderStrategy.fromJson(row.text("strategy")));
  }
}
