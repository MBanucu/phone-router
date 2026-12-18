package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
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

/** JVM tests for revoking a gadget token and withdrawing its endpoints. */
public final class GadgetRevocationTest {
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-gadget-revocation-test");
    try {
      revokeClearsTokenHashAndWithdrawsEndpoints(directory.resolve("revoke.db"));
      revokeWithdrawsAllEndpointsOfGadget(directory.resolve("all-endpoints.db"));
      revokeKeepsOtherGadgetEndpoints(directory.resolve("other-gadget.db"));
      revokeMissingGadgetReturnsNotFound(directory.resolve("missing.db"));
      revokeRejectsUnsupportedMethod(directory.resolve("method.db"));
      revokeRollsBackTokenHashWhenWithdrawFails(directory.resolve("rollback.db"));
      revokePublishesRetiredEventAndAudit(directory.resolve("events.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS GadgetRevocationTest");
  }

  private static void revokeClearsTokenHashAndWithdrawsEndpoints(Path databaseFile)
      throws Exception {
    Registry registry = registry(databaseFile);
    GadgetToken token = GadgetToken.generate();
    registry.gadgets.create(
        new Gadget("laptop-agent", Provider.NIXOS, Optional.of(token.tokenHash())));
    registry.endpoints.flip(endpoint("herdr", "laptop-agent", "https://one.example"));

    Response response = send(registry.handler, "POST", "/_admin/gadgets/laptop-agent/revoke", "");

    assertEquals(200, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    Gadget revoked = Gadget.fromJson(bodyText(response));
    assertEquals("laptop-agent", revoked.name());
    assertEquals(Optional.empty(), revoked.tokenHash());
    Gadget stored = registry.gadgets.findByName("laptop-agent").orElseThrow();
    assertEquals(Optional.empty(), stored.tokenHash());
    assertEquals(Optional.empty(), registry.endpoints.findByService("herdr"));
  }

  private static void revokeWithdrawsAllEndpointsOfGadget(Path databaseFile) throws Exception {
    Registry registry = registry(databaseFile);
    registry.gadgets.create(
        new Gadget(
            "laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.generate().tokenHash())));
    registry.endpoints.flip(endpoint("herdr", "laptop-agent", "https://one.example"));
    registry.endpoints.flip(endpoint("notes", "laptop-agent", "https://notes.example"));

    Response response = send(registry.handler, "POST", "/_admin/gadgets/laptop-agent/revoke", "");

    assertEquals(200, response.status());
    assertEquals(Optional.empty(), registry.endpoints.findByService("herdr"));
    assertEquals(Optional.empty(), registry.endpoints.findByService("notes"));
  }

  private static void revokeKeepsOtherGadgetEndpoints(Path databaseFile) throws Exception {
    Registry registry = registry(databaseFile);
    GadgetToken revokedToken = GadgetToken.generate();
    GadgetToken keptToken = GadgetToken.generate();
    registry.gadgets.create(
        new Gadget("laptop-agent", Provider.NIXOS, Optional.of(revokedToken.tokenHash())));
    registry.gadgets.create(
        new Gadget("phone-agent", Provider.TERMUX, Optional.of(keptToken.tokenHash())));
    registry.endpoints.flip(endpoint("herdr", "laptop-agent", "https://one.example"));
    registry.endpoints.flip(endpoint("notes", "phone-agent", "https://notes.example"));

    Response response = send(registry.handler, "POST", "/_admin/gadgets/laptop-agent/revoke", "");

    assertEquals(200, response.status());
    assertEquals(Optional.empty(), registry.endpoints.findByService("herdr"));
    assertEquals(
        Optional.of(endpoint("notes", "phone-agent", "https://notes.example")),
        registry.endpoints.findByService("notes"));
    Gadget other = registry.gadgets.findByName("phone-agent").orElseThrow();
    assertEquals(Optional.of(keptToken.tokenHash()), other.tokenHash());
  }

  private static void revokeMissingGadgetReturnsNotFound(Path databaseFile) throws Exception {
    Registry registry = registry(databaseFile);

    Response response = send(registry.handler, "POST", "/_admin/gadgets/missing-agent/revoke", "");

    assertEquals(404, response.status());
  }

  private static void revokeRejectsUnsupportedMethod(Path databaseFile) throws Exception {
    Registry registry = registry(databaseFile);
    registry.gadgets.create(
        new Gadget(
            "laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.generate().tokenHash())));

    Response response = send(registry.handler, "GET", "/_admin/gadgets/laptop-agent/revoke", "");

    assertEquals(405, response.status());
    assertEquals("POST", response.headers().get("Allow"));
  }

  private static void revokeRollsBackTokenHashWhenWithdrawFails(Path databaseFile)
      throws Exception {
    Registry registry = registry(databaseFile);
    GadgetToken token = GadgetToken.generate();
    registry.gadgets.create(
        new Gadget("laptop-agent", Provider.NIXOS, Optional.of(token.tokenHash())));
    registry.endpoints.flip(endpoint("herdr", "laptop-agent", "https://one.example"));
    rejectEndpointDeletes(registry.database, "laptop-agent");
    GadgetRevocation revocation = new GadgetRevocation(registry.database);

    assertThrows(IllegalStateException.class, () -> revocation.revoke("laptop-agent"));

    Gadget stored = registry.gadgets.findByName("laptop-agent").orElseThrow();
    assertEquals(Optional.of(token.tokenHash()), stored.tokenHash());
    assertEquals(
        Optional.of(endpoint("herdr", "laptop-agent", "https://one.example")),
        registry.endpoints.findByService("herdr"));
  }

  private static void revokePublishesRetiredEventAndAudit(Path databaseFile) throws Exception {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    EventHub hub = new EventHub();
    List<String> events = new java.util.ArrayList<>();
    hub.subscribe(java.util.Set.of("herdr"), events::add);
    RouterHandler handler =
        new RouterHandler(
            database,
            new dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter(
                1000, 1000.0, System::nanoTime),
            token -> false,
            hub);
    SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    gadgets.create(
        new Gadget(
            "laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.generate().tokenHash())));
    endpoints.flip(endpoint("herdr", "laptop-agent", "https://one.example"));

    Response response = send(handler, "POST", "/_admin/gadgets/laptop-agent/revoke", "");

    assertEquals(200, response.status());
    assertEquals(1, events.size());
    Map<?, ?> event = (Map<?, ?>) dev.mbanucu.phonerouter.core.json.Json.parse(events.get(0));
    assertEquals("endpoint.retired", event.get("type"));
    assertEquals("herdr", event.get("service"));
    Response audit = send(handler, "GET", "/_admin/audit", "");
    String auditBody = bodyText(audit);
    assertEquals(true, auditBody.contains("\"action\":\"revoke\""));
    assertEquals(true, auditBody.contains("\"action\":\"withdraw\""));
  }

  private static void rejectEndpointDeletes(SqlDatabase database, String gadget) {
    String quoted = "'" + gadget.replace("'", "''") + "'";
    database.execute(
        "CREATE TRIGGER reject_endpoint_delete BEFORE DELETE ON "
            + RegistrySchema.ENDPOINTS_TABLE
            + " WHEN OLD.gadget = "
            + quoted
            + " BEGIN SELECT RAISE(ABORT, 'withdraw rejected'); END",
        List.of());
  }

  private static final class Registry {
    final SqlDatabase database;
    final RouterHandler handler;
    final SqliteGadgetDao gadgets;
    final SqliteEndpointDao endpoints;

    Registry(
        SqlDatabase database,
        RouterHandler handler,
        SqliteGadgetDao gadgets,
        SqliteEndpointDao endpoints) {
      this.database = database;
      this.handler = handler;
      this.gadgets = gadgets;
      this.endpoints = endpoints;
    }
  }

  private static Registry registry(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    return new Registry(
        database,
        new RouterHandler(database),
        new SqliteGadgetDao(database),
        new SqliteEndpointDao(database));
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

  private static Endpoint endpoint(String service, String gadget, String address) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        1_700_000_000_000L,
        1_700_000_300_000L,
        EndpointHealth.HEALTHY,
        1_700_000_100_000L,
        Optional.empty(),
        List.of());
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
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

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
