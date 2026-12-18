package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqlRow;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for the SQLite route DAO, run against the sqlite3 CLI. */
public final class SqliteRouteDaoTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-route-dao-test");
    try {
      createAndFindRoute(directory);
      findMissingRouteReturnsEmpty(directory);
      findAllReturnsRoutesSortedByName(directory);
      updateReplacesRouteFields(directory);
      updateMissingRouteReturnsFalse(directory);
      deleteRemovesRoute(directory);
      deleteMissingRouteReturnsFalse(directory);
      createRejectsDuplicateName(directory);
      createRejectsDuplicatePublicPath(directory);
      persistsEnumWireValues(directory);
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS SqliteRouteDaoTest");
  }

  private static void createAndFindRoute(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("create.db"));
    Route route = herdrRoute();

    dao.create(route);

    assertEquals(Optional.of(route), dao.findByName("herdr"));
  }

  private static void findMissingRouteReturnsEmpty(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("missing.db"));

    assertEquals(Optional.empty(), dao.findByName("herdr"));
  }

  private static void findAllReturnsRoutesSortedByName(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("find-all.db"));
    Route zeta = route("zeta", "/zeta", "http://127.0.0.1:9000");
    Route alpha = route("alpha", "/alpha", "http://127.0.0.1:9001");
    dao.create(zeta);
    dao.create(alpha);

    assertEquals(List.of(alpha, zeta), dao.findAll());
  }

  private static void updateReplacesRouteFields(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("update.db"));
    dao.create(herdrRoute());
    Route updated = pausedHerdrRoute();

    boolean changed = dao.update(updated);

    assertEquals(true, changed);
    assertEquals(Optional.of(updated), dao.findByName("herdr"));
  }

  private static void updateMissingRouteReturnsFalse(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("update-missing.db"));

    assertEquals(false, dao.update(herdrRoute()));
  }

  private static void deleteRemovesRoute(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("delete.db"));
    dao.create(herdrRoute());

    boolean deleted = dao.delete("herdr");

    assertEquals(true, deleted);
    assertEquals(Optional.empty(), dao.findByName("herdr"));
  }

  private static void deleteMissingRouteReturnsFalse(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("delete-missing.db"));

    assertEquals(false, dao.delete("herdr"));
  }

  private static void createRejectsDuplicateName(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("duplicate-name.db"));
    dao.create(herdrRoute());

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class,
            () -> dao.create(route("herdr", "/other", "http://127.0.0.1:9999")));

    assertContains("UNIQUE", error.getMessage());
  }

  private static void createRejectsDuplicatePublicPath(Path directory) {
    SqliteRouteDao dao = openDao(directory.resolve("duplicate-path.db"));
    dao.create(herdrRoute());

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class,
            () -> dao.create(route("other", "/herdr", "http://127.0.0.1:9999")));

    assertContains("public_path", error.getMessage());
  }

  private static void persistsEnumWireValues(Path directory) {
    SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("wire-values.db"));
    applySchema(database);
    SqliteRouteDao dao = new SqliteRouteDao(database);
    dao.create(herdrRoute());

    SqlRow row =
        database.query("SELECT provider, handover_mode FROM routes", List.of()).get(0);

    assertEquals("nixos", row.text("provider"));
    assertEquals("ack-barrier", row.text("handover_mode"));
  }

  private static SqliteRouteDao openDao(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    applySchema(database);
    return new SqliteRouteDao(database);
  }

  private static void applySchema(SqliteCliDatabase database) {
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
  }

  private static Route herdrRoute() {
    return new Route(
        "herdr",
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/herdr",
        "http://127.0.0.1:7681",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.CLOUDFLARE_QUICK,
        ResolutionMode.REDIRECT,
        TunnelOwner.SUPERVISED,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "via ttyd");
  }

  private static Route pausedHerdrRoute() {
    return new Route(
        "herdr",
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/herdr",
        "http://127.0.0.1:7682",
        AuthMode.PER_SERVICE_TOKEN,
        RouteStatus.PAUSED,
        TunnelProvider.BORE,
        ResolutionMode.DIRECTORY,
        TunnelOwner.SERVICE,
        UpdateMode.PULL_ONLY,
        HandoverMode.OVERLAP_TIMER,
        ShortcutMode.LOCAL_ONLY,
        "paused for maintenance");
  }

  private static Route route(String name, String publicPath, String upstream) {
    return new Route(
        name,
        Provider.TERMUX,
        Protocol.HTTP_API,
        publicPath,
        upstream,
        AuthMode.PUBLIC,
        RouteStatus.DRAFT,
        TunnelProvider.AUTO,
        ResolutionMode.DIRECTORY,
        TunnelOwner.PHONE,
        UpdateMode.PULL_ONLY,
        HandoverMode.IMMEDIATE,
        ShortcutMode.NEVER,
        "");
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static <T extends RuntimeException> T assertThrows(
      Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
