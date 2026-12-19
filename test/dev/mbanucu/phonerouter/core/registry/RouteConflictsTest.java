package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for shared route name/public-path conflict checks. */
public final class RouteConflictsTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-route-conflicts-test");
    try {
      createConflictReportsDuplicateNameAndPath(directory);
      publicPathConflictAllowsOwnPathAndRejectsOtherOwner(directory);
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS RouteConflictsTest");
  }

  private static void createConflictReportsDuplicateNameAndPath(Path directory) {
    SqliteRouteDao routes = openDao(directory.resolve("create.db"));
    Route herdr = route("herdr", "/herdr");
    routes.create(herdr);

    assertEquals(Optional.empty(), RouteConflicts.createConflict(routes, route("new", "/new")));
    assertEquals(
        Optional.of("route already exists: herdr"),
        RouteConflicts.createConflict(routes, route("herdr", "/other")));
    assertEquals(
        Optional.of("publicPath already in use: /herdr"),
        RouteConflicts.createConflict(routes, route("other", "/herdr")));
  }

  private static void publicPathConflictAllowsOwnPathAndRejectsOtherOwner(Path directory) {
    SqliteRouteDao routes = openDao(directory.resolve("path.db"));
    routes.create(route("herdr", "/herdr"));

    assertEquals(
        Optional.empty(), RouteConflicts.publicPathConflict(routes, route("herdr", "/herdr")));
    assertEquals(
        Optional.of("publicPath already in use: /herdr"),
        RouteConflicts.publicPathConflict(routes, route("other", "/herdr")));
  }

  private static SqliteRouteDao openDao(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return new SqliteRouteDao(database);
  }

  private static Route route(String name, String publicPath) {
    return new Route(
        name,
        Provider.TERMUX,
        Protocol.WEBSITE,
        publicPath,
        "http://127.0.0.1:7684",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.PINGGY,
        ResolutionMode.REDIRECT,
        TunnelOwner.SERVICE,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "herdr via ttyd");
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
