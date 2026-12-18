package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for the SQLite managed-services config DAO, run against the sqlite3 CLI. */
public final class SqliteManagedServiceDaoTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-managed-service-dao-test");
    try {
      createAndFindRoundTrips(directory.resolve("round-trip.db"));
      findAllSortsByService(directory.resolve("sorted.db"));
      updateChangesStoredConfig(directory.resolve("update.db"));
      deleteRemovesConfig(directory.resolve("delete.db"));
      missingServiceReturnsEmpty(directory.resolve("missing.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS SqliteManagedServiceDaoTest");
  }

  private static void createAndFindRoundTrips(Path databaseFile) {
    SqliteManagedServiceDao dao = openDao(databaseFile);
    ManagedService service = service("herdr", 7681);

    boolean created = dao.create(service);

    if (!created) {
      throw new AssertionError("create should report a changed row");
    }
    assertEquals(Optional.of(service), dao.findByService("herdr"));
  }

  private static void findAllSortsByService(Path databaseFile) {
    SqliteManagedServiceDao dao = openDao(databaseFile);
    dao.create(service("zeta", 9001));
    dao.create(service("alpha", 9000));

    assertEquals(List.of(service("alpha", 9000), service("zeta", 9001)), dao.findAll());
  }

  private static void updateChangesStoredConfig(Path databaseFile) {
    SqliteManagedServiceDao dao = openDao(databaseFile);
    dao.create(service("herdr", 7681));
    ManagedService updated = service("herdr", 7682);

    boolean changed = dao.update(updated);

    if (!changed) {
      throw new AssertionError("update should report a changed row");
    }
    assertEquals(Optional.of(updated), dao.findByService("herdr"));
  }

  private static void deleteRemovesConfig(Path databaseFile) {
    SqliteManagedServiceDao dao = openDao(databaseFile);
    dao.create(service("herdr", 7681));

    boolean removed = dao.delete("herdr");

    if (!removed) {
      throw new AssertionError("delete should report a changed row");
    }
    assertEquals(Optional.empty(), dao.findByService("herdr"));
    assertEquals(false, dao.delete("herdr"));
  }

  private static void missingServiceReturnsEmpty(Path databaseFile) {
    SqliteManagedServiceDao dao = openDao(databaseFile);

    assertEquals(Optional.empty(), dao.findByService("missing"));
    assertEquals(false, dao.update(service("missing", 8080)));
  }

  private static ManagedService service(String name, int port) {
    return new ManagedService(
        name,
        port,
        new ProviderStrategy(
            List.of(TunnelProvider.CLOUDFLARE_QUICK),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static SqliteManagedServiceDao openDao(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return new SqliteManagedServiceDao(database);
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
