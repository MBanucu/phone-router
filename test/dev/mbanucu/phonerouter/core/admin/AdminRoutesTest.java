package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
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
import java.util.Map;

/** JVM tests for the /_admin/routes CRUD API. */
public final class AdminRoutesTest {
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-admin-routes-test");
    try {
      listRoutesInitiallyReturnsEmptyArray(directory);
      createRouteReturnsCreatedJson(directory);
      listRoutesReturnsRoutesSortedByName(directory);
      getRouteByNameReturnsRouteJson(directory);
      getMissingRouteReturnsNotFound(directory);
      putRouteReplacesExistingRoute(directory);
      putMissingRouteReturnsNotFound(directory);
      putRejectsMismatchedRouteName(directory);
      putRejectsDuplicatePublicPath(directory);
      deleteRouteRemovesIt(directory);
      deleteMissingRouteReturnsNotFound(directory);
      createRejectsMalformedJson(directory);
      createRejectsInvalidRoute(directory);
      createRejectsDuplicateName(directory);
      createRejectsDuplicatePublicPath(directory);
      unsupportedMethodReturnsMethodNotAllowed(directory);
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AdminRoutesTest");
  }

  private static void listRoutesInitiallyReturnsEmptyArray(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("list-empty.db"));

    Response response = send(handler, "GET", "/_admin/routes", "");

    assertEquals(200, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    assertEquals("[]", bodyText(response));
  }

  private static void createRouteReturnsCreatedJson(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("create.db"));
    Route route = herdrRoute();

    Response response = send(handler, "POST", "/_admin/routes", route.toJson());

    assertEquals(201, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    assertEquals(route.toJson(), bodyText(response));
  }

  private static void listRoutesReturnsRoutesSortedByName(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("list.db"));
    Route zeta = route("zeta", "/zeta", "http://127.0.0.1:9000");
    Route alpha = route("alpha", "/alpha", "http://127.0.0.1:9001");
    send(handler, "POST", "/_admin/routes", zeta.toJson());
    send(handler, "POST", "/_admin/routes", alpha.toJson());

    Response response = send(handler, "GET", "/_admin/routes", "");

    assertEquals(200, response.status());
    assertEquals("[" + alpha.toJson() + "," + zeta.toJson() + "]", bodyText(response));
  }

  private static void getRouteByNameReturnsRouteJson(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("get.db"));
    Route route = herdrRoute();
    send(handler, "POST", "/_admin/routes", route.toJson());

    Response response = send(handler, "GET", "/_admin/routes/herdr", "");

    assertEquals(200, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    assertEquals(route.toJson(), bodyText(response));
  }

  private static void getMissingRouteReturnsNotFound(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("get-missing.db"));

    Response response = send(handler, "GET", "/_admin/routes/missing", "");

    assertEquals(404, response.status());
  }

  private static void putRouteReplacesExistingRoute(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("put.db"));
    send(handler, "POST", "/_admin/routes", herdrRoute().toJson());
    Route updated = pausedHerdrRoute();

    Response response = send(handler, "PUT", "/_admin/routes/herdr", updated.toJson());

    assertEquals(200, response.status());
    assertEquals(updated.toJson(), bodyText(response));
    assertEquals(updated.toJson(), bodyText(send(handler, "GET", "/_admin/routes/herdr", "")));
  }

  private static void putMissingRouteReturnsNotFound(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("put-missing.db"));

    Response response = send(handler, "PUT", "/_admin/routes/herdr", herdrRoute().toJson());

    assertEquals(404, response.status());
  }

  private static void putRejectsMismatchedRouteName(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("put-mismatch.db"));
    send(handler, "POST", "/_admin/routes", herdrRoute().toJson());
    Route mismatched = route("other", "/herdr", "http://127.0.0.1:9999");

    Response response = send(handler, "PUT", "/_admin/routes/herdr", mismatched.toJson());

    assertEquals(400, response.status());
  }

  private static void putRejectsDuplicatePublicPath(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("put-duplicate-path.db"));
    send(handler, "POST", "/_admin/routes", herdrRoute().toJson());
    Route other = route("other", "/other", "http://127.0.0.1:9999");
    send(handler, "POST", "/_admin/routes", other.toJson());
    Route duplicate = route("other", "/herdr", "http://127.0.0.1:9999");

    Response response = send(handler, "PUT", "/_admin/routes/other", duplicate.toJson());

    assertEquals(409, response.status());
    assertEquals(other.toJson(), bodyText(send(handler, "GET", "/_admin/routes/other", "")));
  }

  private static void deleteRouteRemovesIt(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("delete.db"));
    send(handler, "POST", "/_admin/routes", herdrRoute().toJson());

    Response response = send(handler, "DELETE", "/_admin/routes/herdr", "");

    assertEquals(204, response.status());
    assertEquals(404, send(handler, "GET", "/_admin/routes/herdr", "").status());
    assertEquals("[]", bodyText(send(handler, "GET", "/_admin/routes", "")));
  }

  private static void deleteMissingRouteReturnsNotFound(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("delete-missing.db"));

    Response response = send(handler, "DELETE", "/_admin/routes/herdr", "");

    assertEquals(404, response.status());
  }

  private static void createRejectsMalformedJson(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("malformed.db"));

    Response response = send(handler, "POST", "/_admin/routes", "{bad json");

    assertEquals(400, response.status());
  }

  private static void createRejectsInvalidRoute(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("invalid.db"));

    Response response = send(handler, "POST", "/_admin/routes", "{}");

    assertEquals(400, response.status());
  }

  private static void createRejectsDuplicateName(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("duplicate-name.db"));
    send(handler, "POST", "/_admin/routes", herdrRoute().toJson());
    Route duplicate = route("herdr", "/other", "http://127.0.0.1:9999");

    Response response = send(handler, "POST", "/_admin/routes", duplicate.toJson());

    assertEquals(409, response.status());
  }

  private static void createRejectsDuplicatePublicPath(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("duplicate-path.db"));
    send(handler, "POST", "/_admin/routes", herdrRoute().toJson());
    Route duplicate = route("other", "/herdr", "http://127.0.0.1:9999");

    Response response = send(handler, "POST", "/_admin/routes", duplicate.toJson());

    assertEquals(409, response.status());
  }

  private static void unsupportedMethodReturnsMethodNotAllowed(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("method.db"));

    Response response = send(handler, "PATCH", "/_admin/routes", "");

    assertEquals(405, response.status());
  }

  private static RouterHandler handler(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    return new RouterHandler(database);
  }

  private static Response send(RouterHandler handler, String method, String target, String body)
      throws Exception {
    Map<String, String> headers =
        body.isEmpty() ? Collections.emptyMap() : Map.of("Content-Type", "application/json");
    return handler.handle(
        new Request(method, target, headers, body.getBytes(StandardCharsets.UTF_8)));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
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

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
