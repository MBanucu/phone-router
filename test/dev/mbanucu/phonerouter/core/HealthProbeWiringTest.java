package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.health.HealthProbe;
import dev.mbanucu.phonerouter.core.health.HealthProbeKind;
import dev.mbanucu.phonerouter.core.health.HealthProbeRegistry;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.HealthProbeTunnelProbe;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.TunnelHealthProbe;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import dev.mbanucu.phonerouter.core.tunnel.TunnelSupervisor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Wiring test: production tunnel health checks run through the HealthProbe SPI. */
public final class HealthProbeWiringTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-health-wiring-test");
    try {
      productionSourcesUseHealthProbeSpi();
      routerHandlerDefaultSupervisorUsesSpi(directory.resolve("router.db"));
      productionSupervisorProbesHttpAndTcpThroughSpi(directory.resolve("supervisor.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS HealthProbeWiringTest");
  }

  private static void productionSourcesUseHealthProbeSpi() throws IOException {
    String routerHandler =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/core/RouterHandler.java"));
    assertContains(routerHandler, "HealthProbeTunnelProbe.production()");
    assertNotContains(routerHandler, "HttpTunnelHealthProbe");

    String supervisor =
        Files.readString(
            Path.of("app/src/dev/mbanucu/phonerouter/core/tunnel/TunnelSupervisor.java"));
    assertContains(supervisor, "HealthProbeTunnelProbe.production()");
    assertContains(supervisor, "healthProbe.isHealthy(service, address)");
    assertNotContains(supervisor, "HttpTunnelHealthProbe");

    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));
    assertContains(service, "new RouterHandler(");
    assertNotContains(service, "HttpTunnelHealthProbe");

    String tunnelProbe =
        Files.readString(
            Path.of("app/src/dev/mbanucu/phonerouter/core/tunnel/HealthProbeTunnelProbe.java"));
    assertContains(tunnelProbe, "HealthProbeEvaluator");
    assertContains(tunnelProbe, "TunnelHealthStrategies");
    assertContains(tunnelProbe, "HealthProbeRegistry");
  }

  private static void routerHandlerDefaultSupervisorUsesSpi(Path databaseFile) {
    SqliteCliDatabase database = database(databaseFile);
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    RouterHandler router = new RouterHandler(database, token -> false, registry);
    try {
      TunnelHealthProbe probe = router.tunnels().healthProbe();
      assertTrue(
          probe instanceof HealthProbeTunnelProbe,
          "RouterHandler production default must install the SPI tunnel probe");
      HealthProbeTunnelProbe spiProbe = (HealthProbeTunnelProbe) probe;
      assertEquals(
          List.of(
              HealthProbeKind.HTTP,
              HealthProbeKind.PROCESS_ALIVE,
              HealthProbeKind.SCRIPT,
              HealthProbeKind.SSH_BANNER,
              HealthProbeKind.TCP,
              HealthProbeKind.WEBSOCKET),
          spiProbe.registry().probes().stream().map(HealthProbe::kind).toList());
      assertTrue(spiProbe.strategies().forScheme("https").isPresent(), "https selects a strategy");
      assertTrue(spiProbe.strategies().forScheme("tcp").isPresent(), "tcp selects a strategy");
      HealthProbeRegistry probes = spiProbe.registry();
      assertEquals(HealthProbeKind.HTTP, probes.probes().get(0).kind());
    } finally {
      router.alerts().close();
    }
  }

  private static void productionSupervisorProbesHttpAndTcpThroughSpi(Path databaseFile)
      throws Exception {
    SqliteCliDatabase database = database(databaseFile);
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    FakePlugin http =
        new FakePlugin(
            TunnelProvider.CLOUDFLARE_QUICK,
            capabilities(TunnelProtocol.HTTP),
            "https://unused.example");
    FakePlugin tcp =
        new FakePlugin(
            TunnelProvider.PINGGY, capabilities(TunnelProtocol.TCP), "tcp://127.0.0.1:1");
    registry.registerFactory(() -> http);
    registry.registerFactory(() -> tcp);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    ProviderSelector selector =
        new ProviderSelector(
            registry,
            dev.mbanucu.phonerouter.core.tunnel.ProviderQuota.allAvailable(),
            new dev.mbanucu.phonerouter.core.audit.SqliteAuditDao(database));
    TunnelSupervisor supervisor = new TunnelSupervisor(registry, selector, endpoints, () -> NOW);
    try {
      try (HttpServer server =
          new HttpServer(
              InetAddress.getLoopbackAddress(), 0, request -> Response.text(404, "missing"))) {
        server.start();
        try {
          http.address("http://127.0.0.1:" + server.port() + "/");
          Endpoint started =
              supervisor.start(
                  new ManagedService(
                      "herdr",
                      7681,
                      new ProviderStrategy(
                          List.of(TunnelProvider.CLOUDFLARE_QUICK),
                          new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false))));
          assertEquals("http://127.0.0.1:" + server.port() + "/", started.endpoint());
          assertEquals(EndpointHealth.HEALTHY, started.health());
        } finally {
          server.close();
        }
      }
      try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        tcp.address("tcp://127.0.0.1:" + listener.getLocalPort());
        Endpoint started =
            supervisor.start(
                new ManagedService(
                    "ssh",
                    22,
                    new ProviderStrategy(
                        List.of(TunnelProvider.PINGGY),
                        new ProviderConstraints(TunnelProtocol.TCP, Optional.empty(), false))));
        assertEquals("tcp://127.0.0.1:" + listener.getLocalPort(), started.endpoint());
        assertEquals(EndpointHealth.HEALTHY, started.health());
      }
    } finally {
      supervisor.stopAll();
    }
  }

  private static TunnelCapabilities capabilities(TunnelProtocol protocol) {
    return new TunnelCapabilities(
        EnumSet.of(protocol),
        AddressShape.PUBLIC_URL,
        Optional.empty(),
        false,
        false,
        Set.of(TunnelAuth.NONE),
        RunnerRequirement.embedded(),
        "test wiring provider");
  }

  private static SqliteCliDatabase database(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return database;
  }

  private static final class FakePlugin implements TunnelProviderPlugin {
    private final TunnelProvider id;
    private final TunnelCapabilities capabilities;
    private String address;

    FakePlugin(TunnelProvider id, TunnelCapabilities capabilities, String address) {
      this.id = id;
      this.capabilities = capabilities;
      this.address = address;
    }

    void address(String address) {
      this.address = address;
    }

    @Override
    public TunnelProvider id() {
      return id;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return capabilities;
    }

    @Override
    public TunnelEndpoint start(int localPort) {
      return new TunnelEndpoint(id, address, Optional.empty());
    }

    @Override
    public EndpointHealth health() {
      return EndpointHealth.HEALTHY;
    }

    @Override
    public void stop() {}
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
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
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
