package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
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

/** JVM tests for registry export and import over the admin HTTP API. */
public final class RegistryTransferTest {
  private static final String JSON_TYPE = "application/json; charset=utf-8";
  private static final String EXPORT_PATH = "/_admin/export";
  private static final String IMPORT_PATH = "/_admin/import";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-registry-transfer-test");
    try {
      exportEmptyRegistryReturnsEmptyArrays(directory);
      exportThenImportRestoresDeletedRoute(directory);
      importRoundTripsEndpointFieldsAndGeneration(directory);
      importUpsertsWithoutDeletingUnlistedRoutes(directory);
      importRejectsMalformedJson(directory);
      importRejectsInvalidRoute(directory);
      importRejectsConflictingPublicPath(directory);
      importWritesAuditAndPublishesEndpointEvent(directory.resolve("import-events.db"));
      unsupportedMethodReturnsMethodNotAllowed(directory);
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS RegistryTransferTest");
  }

  private static void exportEmptyRegistryReturnsEmptyArrays(Path directory) throws Exception {
    Registry registry = registry(directory.resolve("empty.db"));

    Response response = send(registry.handler, "GET", EXPORT_PATH, "");

    assertEquals(200, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    assertEquals("{\"routes\":[],\"endpoints\":[]}", bodyText(response));
  }

  private static void exportThenImportRestoresDeletedRoute(Path directory) throws Exception {
    Registry registry = registry(directory.resolve("restore-route.db"));
    send(registry.handler, "POST", "/_admin/routes", herdrRoute().toJson());
    String exported = bodyText(send(registry.handler, "GET", EXPORT_PATH, ""));
    send(registry.handler, "DELETE", "/_admin/routes/herdr", "");
    assertEquals(404, send(registry.handler, "GET", "/_admin/routes/herdr", "").status());

    Response response = send(registry.handler, "POST", IMPORT_PATH, exported);

    assertEquals(200, response.status());
    assertEquals(exported, bodyText(response));
    Response restored = send(registry.handler, "GET", "/_admin/routes/herdr", "");
    assertEquals(200, restored.status());
    assertEquals(herdrRoute().toJson(), bodyText(restored));
    assertEquals(exported, bodyText(send(registry.handler, "GET", EXPORT_PATH, "")));
  }

  private static void importRoundTripsEndpointFieldsAndGeneration(Path directory) throws Exception {
    Registry registry = registry(directory.resolve("restore-endpoint.db"));
    Endpoint exportedEndpoint =
        registry.endpoints.flip(endpoint("herdr", "https://one.example", 1));
    String exported = bodyText(send(registry.handler, "GET", EXPORT_PATH, ""));
    registry.endpoints.flip(endpoint("herdr", "https://two.example", 1));

    Response response = send(registry.handler, "POST", IMPORT_PATH, exported);

    assertEquals(200, response.status());
    assertEquals(exported, bodyText(response));
    assertEquals(Optional.of(exportedEndpoint), registry.endpoints.findByService("herdr"));
  }

  private static void importUpsertsWithoutDeletingUnlistedRoutes(Path directory) throws Exception {
    Registry registry = registry(directory.resolve("upsert.db"));
    Route existing = herdrRoute();
    send(registry.handler, "POST", "/_admin/routes", existing.toJson());
    Route added = route("notes", "/notes", "http://127.0.0.1:9001");
    send(registry.handler, "POST", "/_admin/routes", added.toJson());
    String exported = bodyText(send(registry.handler, "GET", EXPORT_PATH, ""));
    Route updated = pausedHerdrRoute();
    Route changed = route("notes", "/notes", "http://127.0.0.1:9999");
    send(registry.handler, "PUT", "/_admin/routes/herdr", updated.toJson());
    send(registry.handler, "PUT", "/_admin/routes/notes", changed.toJson());

    send(registry.handler, "POST", IMPORT_PATH, exported);

    assertEquals(
        existing.toJson(), bodyText(send(registry.handler, "GET", "/_admin/routes/herdr", "")));
    assertEquals(
        added.toJson(), bodyText(send(registry.handler, "GET", "/_admin/routes/notes", "")));
  }

  private static void importRejectsMalformedJson(Path directory) throws Exception {
    Registry registry = registry(directory.resolve("malformed.db"));

    Response response = send(registry.handler, "POST", IMPORT_PATH, "{bad json");

    assertEquals(400, response.status());
  }

  private static void importRejectsInvalidRoute(Path directory) throws Exception {
    Registry registry = registry(directory.resolve("invalid.db"));
    String body = "{\"routes\":[{}],\"endpoints\":[]}";

    Response response = send(registry.handler, "POST", IMPORT_PATH, body);

    assertEquals(400, response.status());
  }

  private static void importRejectsConflictingPublicPath(Path directory) throws Exception {
    Registry registry = registry(directory.resolve("conflict.db"));
    send(registry.handler, "POST", "/_admin/routes", herdrRoute().toJson());
    Route clash = route("other", "/herdr", "http://127.0.0.1:9999");
    String body = "{\"routes\":[" + clash.toJson() + "],\"endpoints\":[]}";

    Response response = send(registry.handler, "POST", IMPORT_PATH, body);

    assertEquals(409, response.status());
    assertEquals(404, send(registry.handler, "GET", "/_admin/routes/other", "").status());
  }

  private static void importWritesAuditAndPublishesEndpointEvent(Path databaseFile)
      throws Exception {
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
    Endpoint endpoint =
        new Endpoint(
            "herdr",
            "laptop-agent",
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelOwner.SUPERVISED,
            "https://one.example",
            3,
            4_000_000_000_000L,
            4_000_000_300_000L,
            EndpointHealth.HEALTHY,
            4_000_000_100_000L,
            Optional.empty(),
            List.of());
    String body =
        "{\"routes\":[" + herdrRoute().toJson() + "],\"endpoints\":[" + endpoint.toJson() + "]}";

    Response response = send(handler, "POST", IMPORT_PATH, body);

    assertEquals(200, response.status());
    assertEquals(1, events.size());
    Map<?, ?> event = (Map<?, ?>) dev.mbanucu.phonerouter.core.json.Json.parse(events.get(0));
    assertEquals("endpoint.changed", event.get("type"));
    assertEquals("herdr", event.get("service"));
    Response audit = send(handler, "GET", "/_admin/audit", "");
    assertEquals(true, bodyText(audit).contains("\"action\":\"import\""));
  }

  private static void unsupportedMethodReturnsMethodNotAllowed(Path directory) throws Exception {
    Registry registry = registry(directory.resolve("method.db"));

    assertEquals(405, send(registry.handler, "POST", EXPORT_PATH, "").status());
    assertEquals(405, send(registry.handler, "GET", IMPORT_PATH, "").status());
  }

  private static final class Registry {
    final RouterHandler handler;
    final SqliteEndpointDao endpoints;

    Registry(RouterHandler handler, SqliteEndpointDao endpoints) {
      this.handler = handler;
      this.endpoints = endpoints;
    }
  }

  private static Registry registry(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    return new Registry(new RouterHandler(database), endpoints);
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

  private static Endpoint endpoint(String service, String address, long generation) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        generation,
        1_700_000_000_000L,
        1_700_000_300_000L,
        EndpointHealth.HEALTHY,
        1_700_000_100_000L,
        Optional.of("https://fallback.example"),
        List.of(
            new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, 1_700_000_300_000L)));
  }

  private static void deleteRecursively(Path directory) throws IOException {
    if (directory == null) {
      return;
    }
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
