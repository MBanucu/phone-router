package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the GET /<service> redirect to the tunnel endpoint. */
public final class RedirectRoutesTest {
  private static final String CLIENT_ADDRESS = "192.0.2.7";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-redirect-test");
    try {
      redirectKnownServiceToEndpoint(directory);
      redirectWritesAuditEntry(directory);
      redirectPreservesQueryString(directory);
      redirectUnknownServiceReturnsNotFound(directory);
      redirectRejectsUnsupportedMethod(directory);
      redirectDeepPathAppendsPathToEndpoint(directory);
      redirectDeepPathPreservesQueryString(directory);
      redirectUnknownDeepPathReturnsNotFound(directory);
      redirectWithoutRouteReturnsNotFound(directory);
      redirectPausedRouteReturnsNotFound(directory);
      redirectLocalOnlyRouteReturnsNotFound(directory);
      redirectExpiredLeaseReturnsNotFound(directory);
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS RedirectRoutesTest");
  }

  private static void redirectKnownServiceToEndpoint(Path directory) throws Exception {
    RouterHandler handler = handlerWithEndpoint(directory.resolve("known.db"));

    Response response = send(handler, "GET", "/herdr");

    assertEquals(302, response.status());
    assertEquals("https://one.example", response.headers().get("Location"));
    assertEquals(0, response.body().length);
  }

  private static void redirectWritesAuditEntry(Path directory) throws Exception {
    RouterHandler handler = handlerWithEndpoint(directory.resolve("audit.db"));
    send(handler, "GET", "/herdr");

    Response audit = send(handler, "GET", "/_admin/audit");

    List<?> rows = (List<?>) Json.parse(bodyText(audit));
    assertEquals(2, rows.size());
    Map<?, ?> row = (Map<?, ?>) rows.get(1);
    assertEquals("redirect", row.get("action"));
    assertEquals("herdr", row.get("service"));
    assertEquals(CLIENT_ADDRESS, row.get("actor"));
    assertEquals(1L, row.get("generation"));
  }

  private static void redirectPreservesQueryString(Path directory) throws Exception {
    RouterHandler handler = handlerWithEndpoint(directory.resolve("query.db"));

    Response response = send(handler, "GET", "/herdr?refresh=1");

    assertEquals(302, response.status());
    assertEquals("https://one.example?refresh=1", response.headers().get("Location"));
  }

  private static void redirectUnknownServiceReturnsNotFound(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("missing.db"));

    Response response = send(handler, "GET", "/missing");

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static void redirectRejectsUnsupportedMethod(Path directory) throws Exception {
    RouterHandler handler = handlerWithEndpoint(directory.resolve("method.db"));

    Response response = send(handler, "POST", "/herdr");

    assertEquals(405, response.status());
    assertEquals("GET", response.headers().get("Allow"));
  }

  private static void redirectDeepPathAppendsPathToEndpoint(Path directory) throws Exception {
    RouterHandler handler = handlerWithEndpoint(directory.resolve("deep.db"));

    Response response = send(handler, "GET", "/herdr/docs/guide");

    assertEquals(302, response.status());
    assertEquals("https://one.example/docs/guide", response.headers().get("Location"));
  }

  private static void redirectDeepPathPreservesQueryString(Path directory) throws Exception {
    RouterHandler handler = handlerWithEndpoint(directory.resolve("deep-query.db"));

    Response response = send(handler, "GET", "/herdr/docs?tab=api");

    assertEquals(302, response.status());
    assertEquals("https://one.example/docs?tab=api", response.headers().get("Location"));
  }

  private static void redirectUnknownDeepPathReturnsNotFound(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("deep-missing.db"));

    Response response = send(handler, "GET", "/missing/docs");

    assertEquals(404, response.status());
  }

  private static void redirectWithoutRouteReturnsNotFound(Path directory) throws Exception {
    SqliteCliDatabase database = database(directory.resolve("no-route.db"));
    new SqliteEndpointDao(database).flip(endpoint());
    RouterHandler handler = new RouterHandler(database);

    Response response = send(handler, "GET", "/herdr");

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static void redirectPausedRouteReturnsNotFound(Path directory) throws Exception {
    RouterHandler handler =
        handlerWithRoute(directory.resolve("paused.db"), route(RouteStatus.PAUSED));

    Response response = send(handler, "GET", "/herdr");

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static void redirectLocalOnlyRouteReturnsNotFound(Path directory) throws Exception {
    RouterHandler handler =
        handlerWithRoute(
            directory.resolve("local-only.db"), route(RouteStatus.ACTIVE, ShortcutMode.LOCAL_ONLY));

    Response response = send(handler, "GET", "/herdr");

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static void redirectExpiredLeaseReturnsNotFound(Path directory) throws Exception {
    SqliteCliDatabase database = database(directory.resolve("expired.db"));
    new SqliteRouteDao(database).create(route(RouteStatus.ACTIVE));
    long now = System.currentTimeMillis();
    new SqliteEndpointDao(database).flip(endpoint(now - 120_000L, now - 60_000L, now + 3_600_000L));
    RouterHandler handler = new RouterHandler(database);

    Response response = send(handler, "GET", "/herdr");

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static RouterHandler handlerWithEndpoint(Path databaseFile) {
    return handlerWithRoute(databaseFile, route(RouteStatus.ACTIVE));
  }

  private static RouterHandler handlerWithRoute(Path databaseFile, Route route) {
    SqliteCliDatabase database = database(databaseFile);
    new SqliteRouteDao(database).create(route);
    new SqliteEndpointDao(database).flip(endpoint());
    return new RouterHandler(database);
  }

  private static RouterHandler handler(Path databaseFile) {
    return new RouterHandler(database(databaseFile));
  }

  private static SqliteCliDatabase database(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    return database;
  }

  private static Response send(RouterHandler handler, String method, String target)
      throws Exception {
    Map<String, String> headers = Collections.emptyMap();
    return handler.handle(new Request(method, target, headers, new byte[0], CLIENT_ADDRESS));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static Endpoint endpoint() {
    return endpoint(4_000_000_000_000L, 4_000_000_100_000L, 4_000_000_300_000L);
  }

  private static Endpoint endpoint(long issuedAt, long leaseExpiresAt, long expiresAt) {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://one.example",
        1,
        issuedAt,
        expiresAt,
        EndpointHealth.HEALTHY,
        leaseExpiresAt,
        Optional.empty(),
        List.<Candidate>of());
  }

  private static Route route(RouteStatus status) {
    return route(status, ShortcutMode.AUTO);
  }

  private static Route route(RouteStatus status, ShortcutMode shortcutMode) {
    return new Route(
        "herdr",
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/herdr",
        "http://127.0.0.1:7681",
        AuthMode.GATEWAY_LOGIN,
        status,
        TunnelProvider.CLOUDFLARE_QUICK,
        ResolutionMode.REDIRECT,
        TunnelOwner.SUPERVISED,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        shortcutMode,
        "");
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
