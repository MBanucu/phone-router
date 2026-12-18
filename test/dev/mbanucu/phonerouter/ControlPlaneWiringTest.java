package dev.mbanucu.phonerouter;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.controlplane.BuiltInControlPlaneTransports;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneStatusEndpoint;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneTransport;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneTransportKind;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneTransportRegistry;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneTransportStrategy;
import dev.mbanucu.phonerouter.core.events.BuiltInEventTransports;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Wiring test: RouterService installs the built-in control-plane transport registry. */
public final class ControlPlaneWiringTest {
  private static final String DIRECTORY_TOKEN = "directory-secret";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-control-plane-wiring-test");
    try {
      routerServiceWiresBuiltInControlPlaneTransports();
      routerHandlerExposesBuiltInsAndStatusRoute(directory.resolve("wiring.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS ControlPlaneWiringTest");
  }

  private static void routerServiceWiresBuiltInControlPlaneTransports() throws IOException {
    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));
    assertContains(service, "BuiltInControlPlaneTransports.registry");
    assertContains(service, "controlPlaneTransports");
    assertContains(service, "new RouterHandler(");

    String builtIns =
        Files.readString(
            Path.of(
                "app/src/dev/mbanucu/phonerouter/core/controlplane/BuiltInControlPlaneTransports.java"));
    assertNotContains(builtIns, ".start(");
    assertNotContains(builtIns, "ProcessBuilder");
    assertNotContains(builtIns, "Runtime.getRuntime");
  }

  private static void routerHandlerExposesBuiltInsAndStatusRoute(Path databaseFile)
      throws Exception {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    RouterHandler router =
        new RouterHandler(
            database,
            DIRECTORY_TOKEN::equals,
            new TunnelProviderRegistry(),
            new SessionStore(),
            BuiltInEventTransports.registry());

    ControlPlaneTransportRegistry registry = router.controlPlaneTransports();
    assertEquals(
        List.of(
            ControlPlaneTransportKind.CLOUDFLARE_QUICK,
            ControlPlaneTransportKind.DIRECT_LAN,
            ControlPlaneTransportKind.NGROK,
            ControlPlaneTransportKind.TAILSCALE_SERVE),
        registry.transports().stream().map(ControlPlaneTransport::kind).toList());
    assertEquals(ControlPlaneTransportStrategy.defaults(), router.controlPlaneStrategy());
    assertTrue(
        registry.capabilityTable().contains("| ngrok | internet | yes | yes | no |"),
        "wired registry renders the built-in control-plane capabilities");

    Response response =
        router.handle(
            new Request(
                "GET", ControlPlaneStatusEndpoint.PATH, Map.of(), new byte[0]));
    assertEquals(200, response.status());
    JsonObject body = JsonObject.parse(new String(response.body(), StandardCharsets.UTF_8));
    assertEquals(
        List.of("ngrok", "cloudflare-quick", "tailscale-serve", "direct-lan"),
        body.requireStringList("strategy"));
    assertEquals(
        java.util.Optional.of("ngrok"), body.optionalString("selected"));
    assertEquals(4, body.requireObjectList("transports").size());
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected source not to contain <" + forbidden + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
