package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.PublishedName;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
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
import java.util.function.Supplier;

/** JVM test for the directory request handler. */
public final class RouterHandlerTest {
  public static void main(String[] args) throws Exception {
    healthEndpointReturnsJson();
    unknownPathReturnsNotFound();
    rotateServiceRejectsBlankAndMissingRoutes();
    routeCrudPersistsAndRejectsConflicts();
    publishEndpointWiresGadgetBearerAndPersistsDeclaration();
    System.out.println("PASS RouterHandlerTest");
  }

  private static void healthEndpointReturnsJson() throws Exception {
    RouterHandler handler = handler();
    Request request = new Request("GET", "/_health", Collections.emptyMap(), new byte[0]);

    Response response = handler.handle(request);

    assertEquals(200, response.status());
    assertEquals("application/json; charset=utf-8", response.headers().get("Content-Type"));
    assertEquals(
        "{\"ok\":true,\"version\":\"1.0\"}", new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void unknownPathReturnsNotFound() throws Exception {
    RouterHandler handler = handler();
    Request request = new Request("GET", "/missing", Collections.emptyMap(), new byte[0]);

    Response response = handler.handle(request);

    assertEquals(404, response.status());
    assertEquals("text/plain; charset=utf-8", response.headers().get("Content-Type"));
    assertEquals("Not Found", new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void rotateServiceRejectsBlankAndMissingRoutes() {
    RouterHandler handler = handler();
    assertThrows(IllegalArgumentException.class, () -> handler.rotateService(" ", 1_000L, 2_000L));
    assertThrows(
        IllegalStateException.class, () -> handler.rotateService("missing", 1_000L, 2_000L));
  }

  private static void routeCrudPersistsAndRejectsConflicts() throws IOException {
    Path directory = Files.createTempDirectory("phone-router-handler-route-crud-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("registry.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      RouterHandler handler = new RouterHandler(database);
      SqliteRouteDao routes = new SqliteRouteDao(database);
      Route herdr = route("herdr", "/herdr", "http://127.0.0.1:7684");

      assertEquals(herdr, handler.createRoute(herdr));
      assertEquals(herdr, routes.findByName("herdr").orElseThrow());
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.createRoute(herdr), "already exists");
      Route duplicatePath = route("other", "/herdr", "http://127.0.0.1:9999");
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.createRoute(duplicatePath), "publicPath");
      Route missing = route("missing", "/missing", "http://127.0.0.1:9998");
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.updateRoute(missing), "not found");

      Route updated = route("herdr", "/herdr", "http://127.0.0.1:9999");
      assertEquals(updated, handler.updateRoute(updated));
      assertEquals(updated, routes.findByName("herdr").orElseThrow());
      Route other = route("other", "/other", "http://127.0.0.1:9997");
      handler.createRoute(other);
      Route pathConflict = route("herdr", "/other", "http://127.0.0.1:9999");
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.updateRoute(pathConflict), "publicPath");

      assertEquals(true, handler.deleteRoute("herdr"));
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.updateRoute(updated), "not found");
      assertEquals(false, handler.deleteRoute("herdr"));
      assertEquals(false, routes.findByName("herdr").isPresent());
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void publishEndpointWiresGadgetBearerAndPersistsDeclaration() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-handler-publish-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("registry.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      new SqliteGadgetDao(database)
          .create(
              new Gadget(
                  "laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.hash("publish-token"))));
      RouterHandler handler = new RouterHandler(database);
      String body =
          "{\"action\":\"register\",\"name\":\"site.dir\","
              + "\"origin\":\"127.0.0.1:8080\",\"generation\":1,\"ttlSeconds\":60}";
      Request unauthorized =
          new Request(
              "POST",
              "/_publish",
              Map.of("Content-Type", "application/json"),
              body.getBytes(StandardCharsets.UTF_8));
      assertEquals(401, handler.handle(unauthorized).status());

      Request request =
          new Request(
              "POST",
              "/_publish",
              Map.of(
                  "Authorization", "Bearer publish-token",
                  "Content-Type", "application/json"),
              body.getBytes(StandardCharsets.UTF_8));
      Response response = handler.handle(request);
      assertEquals(200, response.status());
      String responseBody = new String(response.body(), StandardCharsets.UTF_8);
      assertEquals(true, responseBody.contains("\"name\":\"site.dir\""));
      assertEquals(true, responseBody.contains("\"generation\":1"));
      SqlitePublishedNameDao names = new SqlitePublishedNameDao(database);
      PublishedName stored = names.findByName("site.dir").orElseThrow();
      assertEquals("127.0.0.1:8080", stored.origin());
      assertEquals("laptop-agent", stored.gadget());
      assertEquals(
          405,
          handler
              .handle(
                  new Request(
                      "GET",
                      "/_publish",
                      Map.of("Authorization", "Bearer publish-token"),
                      new byte[0]))
              .status());
    } finally {
      deleteRecursively(directory);
    }
  }

  private static Route route(String name, String publicPath, String upstream) {
    return new Route(
        name,
        Provider.TERMUX,
        Protocol.WEBSITE,
        publicPath,
        upstream,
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

  private static <T extends RuntimeException> void assertThrowsMessage(
      Class<T> type, Runnable action, String expectedPart) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        if (error.getMessage() == null || !error.getMessage().contains(expectedPart)) {
          throw new AssertionError(
              "expected message containing <" + expectedPart + "> but was " + error, error);
        }
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static RouterHandler handler() {
    SqlDatabase unusedDatabase =
        new SqlDatabase() {
          @Override
          public int execute(String sql, List<String> arguments) {
            throw new AssertionError("unexpected SQL");
          }

          @Override
          public List<SqlRow> query(String sql, List<String> arguments) {
            return List.of();
          }

          @Override
          public <T> T transaction(Supplier<T> work) {
            throw new AssertionError("unexpected SQL");
          }
        };
    return new RouterHandler(unusedDatabase);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
