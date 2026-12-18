package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import dev.mbanucu.phonerouter.core.tunnel.TunnelStartupException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** JVM tests for the /_admin/services phone-managed config API and supervisor wiring. */
public final class AdminServicesTest {
  private static final String JSON_TYPE = "application/json; charset=utf-8";
  private static final long EXPIRES_AT = 4_000_000_000_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-admin-services-test");
    try {
      createStartsTunnelAndResolveReturnsEndpoint(directory.resolve("create.db"));
      createRejectsDuplicateService(directory.resolve("duplicate.db"));
      createRejectsMalformedAndInvalidConfig(directory.resolve("invalid.db"));
      createRollsBackConfigWhenTunnelStartFails(directory.resolve("create-failure.db"));
      createRollsBackConfigWhenNewEndpointIsUnhealthy(directory.resolve("create-unhealthy.db"));
      updateRestartsTunnelAndAdvancesGeneration(directory.resolve("update.db"));
      updateFailureRestoresPreviousConfigAndWithdrawsEndpoint(
          directory.resolve("update-failure.db"));
      updateRejectsMissingMismatchedAndInvalid(directory.resolve("update-invalid.db"));
      deleteStopsTunnelAndWithdrawsEndpoint(directory.resolve("delete.db"));
      unsupportedMethodsAndPaths(directory.resolve("methods.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AdminServicesTest");
  }

  private static void createStartsTunnelAndResolveReturnsEndpoint(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    ManagedService config = config("live", 8080);

    Response created = send(fixture.handler, "POST", "/_admin/services", config.toJson());

    assertEquals(201, created.status());
    assertEquals(JSON_TYPE, created.headers().get("Content-Type"));
    assertEquals(config.toJson(), bodyText(created));
    assertEquals(8080, fixture.plugin.startedPort());

    Response resolved = send(fixture.handler, "GET", "/_resolve/live", "");
    assertEquals(200, resolved.status());
    JsonObject lookup = JsonObject.parse(bodyText(resolved));
    assertEquals("live", lookup.requireString("service"));
    assertEquals("cloudflare-quick", lookup.requireString("provider"));
    assertEquals("https://first.trycloudflare.com", lookup.requireString("endpoint"));
    assertEquals(1L, lookup.requireLong("generation"));
    assertEquals("healthy", lookup.requireString("health"));

    Response listed = send(fixture.handler, "GET", "/_admin/services", "");
    assertEquals(200, listed.status());
    assertEquals("[" + config.toJson() + "]", bodyText(listed));

    Response fetched = send(fixture.handler, "GET", "/_admin/services/live", "");
    assertEquals(200, fetched.status());
    assertEquals(config.toJson(), bodyText(fetched));
  }

  private static void createRejectsDuplicateService(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    send(fixture.handler, "POST", "/_admin/services", config("live", 8080).toJson());

    Response duplicate =
        send(fixture.handler, "POST", "/_admin/services", config("live", 8081).toJson());

    assertEquals(409, duplicate.status());
    assertContains("live", bodyText(duplicate));
  }

  private static void createRejectsMalformedAndInvalidConfig(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);

    assertEquals(400, send(fixture.handler, "POST", "/_admin/services", "{bad").status());
    assertEquals(400, send(fixture.handler, "POST", "/_admin/services", "{}").status());
    assertEquals(404, send(fixture.handler, "GET", "/_admin/services/missing", "").status());
  }

  private static void createRollsBackConfigWhenTunnelStartFails(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    fixture.plugin.failStart(new TunnelStartupException("cloudflared exited early"));

    Response failed =
        send(fixture.handler, "POST", "/_admin/services", config("live", 8080).toJson());

    assertEquals(502, failed.status());
    assertContains("cloudflared exited early", bodyText(failed));
    assertEquals("[]", bodyText(send(fixture.handler, "GET", "/_admin/services", "")));
    assertEquals(404, send(fixture.handler, "GET", "/_resolve/live", "").status());
  }

  private static void createRollsBackConfigWhenNewEndpointIsUnhealthy(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    fixture.healthy = false;

    Response failed =
        send(fixture.handler, "POST", "/_admin/services", config("live", 8080).toJson());

    assertEquals(502, failed.status());
    assertContains("unhealthy", bodyText(failed));
    assertEquals("[]", bodyText(send(fixture.handler, "GET", "/_admin/services", "")));
    assertEquals(404, send(fixture.handler, "GET", "/_resolve/live", "").status());
    assertEquals(1, fixture.plugin.stopCount());
  }

  private static void updateRestartsTunnelAndAdvancesGeneration(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    send(fixture.handler, "POST", "/_admin/services", config("live", 8080).toJson());
    fixture.plugin.address("https://second.trycloudflare.com");
    ManagedService updated = config("live", 8081);

    Response response = send(fixture.handler, "PUT", "/_admin/services/live", updated.toJson());

    assertEquals(200, response.status());
    assertEquals(updated.toJson(), bodyText(response));
    assertEquals(8081, fixture.plugin.startedPort());
    assertEquals(1, fixture.plugin.stopCount());
    JsonObject lookup =
        JsonObject.parse(bodyText(send(fixture.handler, "GET", "/_resolve/live", "")));
    assertEquals("https://second.trycloudflare.com", lookup.requireString("endpoint"));
    assertEquals(2L, lookup.requireLong("generation"));
  }

  private static void updateFailureRestoresPreviousConfigAndWithdrawsEndpoint(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    ManagedService original = config("live", 8080);
    send(fixture.handler, "POST", "/_admin/services", original.toJson());
    fixture.plugin.failStart(new TunnelStartupException("second start failed"));

    Response failed =
        send(fixture.handler, "PUT", "/_admin/services/live", config("live", 8081).toJson());

    assertEquals(502, failed.status());
    assertContains("second start failed", bodyText(failed));
    assertEquals(
        original.toJson(), bodyText(send(fixture.handler, "GET", "/_admin/services/live", "")));
    assertEquals(404, send(fixture.handler, "GET", "/_resolve/live", "").status());
  }

  private static void updateRejectsMissingMismatchedAndInvalid(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    assertEquals(
        404,
        send(fixture.handler, "PUT", "/_admin/services/missing", config("missing", 8080).toJson())
            .status());

    send(fixture.handler, "POST", "/_admin/services", config("live", 8080).toJson());
    Response mismatched =
        send(fixture.handler, "PUT", "/_admin/services/live", config("other", 8080).toJson());
    assertEquals(400, mismatched.status());
    assertContains("live", bodyText(mismatched));
    assertEquals(400, send(fixture.handler, "PUT", "/_admin/services/live", "{bad").status());
    Response unchanged =
        send(fixture.handler, "PUT", "/_admin/services/live", config("live", 8080).toJson());
    assertEquals(200, unchanged.status());
  }

  private static void deleteStopsTunnelAndWithdrawsEndpoint(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    send(fixture.handler, "POST", "/_admin/services", config("live", 8080).toJson());

    Response deleted = send(fixture.handler, "DELETE", "/_admin/services/live", "");

    assertEquals(204, deleted.status());
    assertEquals(1, fixture.plugin.stopCount());
    assertEquals(404, send(fixture.handler, "GET", "/_resolve/live", "").status());
    assertEquals("[]", bodyText(send(fixture.handler, "GET", "/_admin/services", "")));
    assertEquals(404, send(fixture.handler, "DELETE", "/_admin/services/live", "").status());
  }

  private static void unsupportedMethodsAndPaths(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);

    Response collection = send(fixture.handler, "PATCH", "/_admin/services", "");
    assertEquals(405, collection.status());
    assertEquals("GET, POST", collection.headers().get("Allow"));

    Response item = send(fixture.handler, "POST", "/_admin/services/live", "");
    assertEquals(405, item.status());
    assertEquals("GET, PUT, DELETE", item.headers().get("Allow"));

    assertEquals(404, send(fixture.handler, "GET", "/_admin/services/live/extra", "").status());
  }

  private static ManagedService config(String name, int port) {
    return new ManagedService(
        name,
        port,
        new ProviderStrategy(
            List.of(TunnelProvider.CLOUDFLARE_QUICK),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    FakePlugin plugin = new FakePlugin();
    registry.register(plugin);
    Fixture fixture = new Fixture(plugin);
    fixture.handler = new RouterHandler(database, registry, address -> fixture.healthy);
    return fixture;
  }

  private static final class Fixture {
    RouterHandler handler;
    final FakePlugin plugin;
    boolean healthy = true;

    Fixture(FakePlugin plugin) {
      this.plugin = plugin;
    }
  }

  private static final class FakePlugin implements TunnelProviderPlugin {
    private String address = "https://first.trycloudflare.com";
    private int startedPort;
    private int stopCount;
    private RuntimeException startFailure;

    void address(String address) {
      this.address = address;
    }

    void failStart(RuntimeException failure) {
      this.startFailure = failure;
    }

    int startedPort() {
      return startedPort;
    }

    int stopCount() {
      return stopCount;
    }

    @Override
    public TunnelProvider id() {
      return TunnelProvider.CLOUDFLARE_QUICK;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP),
          AddressShape.PUBLIC_URL,
          Optional.empty(),
          false,
          false,
          Set.of(TunnelAuth.NONE),
          RunnerRequirement.binary("cloudflared"),
          "no account");
    }

    @Override
    public TunnelEndpoint start(int localPort) {
      if (startFailure != null) {
        throw startFailure;
      }
      startedPort = localPort;
      return new TunnelEndpoint(TunnelProvider.CLOUDFLARE_QUICK, address, Optional.of(EXPIRES_AT));
    }

    @Override
    public EndpointHealth health() {
      return EndpointHealth.HEALTHY;
    }

    @Override
    public void stop() {
      stopCount++;
    }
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

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
