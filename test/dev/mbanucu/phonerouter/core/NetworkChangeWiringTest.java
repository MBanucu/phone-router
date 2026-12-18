package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.shortcut.InterfaceKind;
import dev.mbanucu.phonerouter.core.shortcut.LocalInterface;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.NetworkChangeReconnect;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.ReconnectBackoff;
import dev.mbanucu.phonerouter.core.tunnel.ReconnectLog;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.TunnelHealthProbe;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * JVM wiring test: RouterHandler's network-change reconnect loop re-probes/restarts unhealthy
 * managed tunnels and asks connected agents to reconnect/re-register, once per stable change.
 */
public final class NetworkChangeWiringTest {
  private static final String TOKEN = "network-change-wiring-token";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-network-change-wiring-test");
    try {
      stableChangeReprobesRestartsTunnelAndReconnectsAgent(directory.resolve("wiring.db"));
      actionFailureRetriesWithBackoff(directory.resolve("retry.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS NetworkChangeWiringTest");
  }

  private static void stableChangeReprobesRestartsTunnelAndReconnectsAgent(Path databaseFile) {
    WiringFixture fixture = fixture(databaseFile);
    Endpoint first =
        fixture
            .router
            .tunnels()
            .start(
                new ManagedService(
                    "herdr",
                    7681,
                    new ProviderStrategy(
                        List.of(TunnelProvider.CLOUDFLARE_QUICK),
                        new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false))));
    assertEquals("https://tunnel-1.example", first.endpoint());
    fixture.probe.markUnhealthy("https://tunnel-1.example");
    AtomicInteger agentClosed = new AtomicInteger();
    fixture.router.agents().commands().connect("laptop", json -> {}, agentClosed::incrementAndGet);

    List<LocalInterface> interfaces = new ArrayList<>();
    interfaces.add(wifi("192.168.1.10"));
    AtomicLong now = new AtomicLong();
    NetworkChangeReconnect loop =
        fixture.router.networkReconnect(
            () -> List.copyOf(interfaces),
            new NetworkChangeReconnect.Config(
                now::get, () -> 0.0, ReconnectBackoff.defaults(), 1_000L, ReconnectLog.NONE));

    loop.tick(0L);
    assertEquals(1L, fixture.router.tunnels().activeEndpoint("herdr").orElseThrow().generation());
    assertEquals(0, agentClosed.get());

    interfaces.clear();
    interfaces.add(wifi("192.168.1.20"));
    now.set(1_000L);
    loop.tick();
    now.set(1_999L);
    loop.tick();
    assertEquals(1L, fixture.router.tunnels().activeEndpoint("herdr").orElseThrow().generation());
    assertEquals(0, agentClosed.get());

    now.set(2_000L);
    loop.tick();
    Endpoint restarted = fixture.router.tunnels().activeEndpoint("herdr").orElseThrow();
    assertEquals(2L, restarted.generation());
    assertEquals("https://tunnel-2.example", restarted.endpoint());
    assertEquals(1, fixture.plugin(0).stopCount());
    assertEquals(1, agentClosed.get());

    now.set(3_000L);
    loop.tick();
    now.set(4_000L);
    loop.tick();
    assertEquals(2L, fixture.router.tunnels().activeEndpoint("herdr").orElseThrow().generation());
    assertEquals(1, agentClosed.get());
    loop.close();
  }

  private static void actionFailureRetriesWithBackoff(Path databaseFile) {
    WiringFixture fixture = fixture(databaseFile);
    fixture
        .router
        .tunnels()
        .start(
            new ManagedService(
                "herdr",
                7681,
                new ProviderStrategy(
                    List.of(TunnelProvider.CLOUDFLARE_QUICK),
                    new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false))));
    fixture.probe.markUnhealthy("https://tunnel-1.example");
    fixture.failOnCreate.set(2);
    List<LocalInterface> interfaces = new ArrayList<>();
    interfaces.add(wifi("192.168.1.10"));
    AtomicLong now = new AtomicLong();
    NetworkChangeReconnect loop =
        fixture.router.networkReconnect(
            () -> List.copyOf(interfaces),
            new NetworkChangeReconnect.Config(
                now::get,
                () -> 0.0,
                new ReconnectBackoff(
                    java.time.Duration.ofMillis(100), java.time.Duration.ofMillis(500), 2.0, 0.5),
                1_000L,
                ReconnectLog.NONE));

    loop.tick(0L);
    interfaces.clear();
    interfaces.add(wifi("192.168.1.20"));
    now.set(1_000L);
    loop.tick();
    now.set(2_000L);
    loop.tick();
    assertEquals(2, fixture.createAttempts.get());
    assertEquals(Optional.empty(), fixture.router.tunnels().activeEndpoint("herdr"));

    now.set(2_049L);
    loop.tick();
    assertEquals(2, fixture.createAttempts.get());
    now.set(2_050L);
    loop.tick();
    assertEquals(3, fixture.createAttempts.get());
    assertEquals(
        "https://tunnel-3.example",
        fixture.router.tunnels().activeEndpoint("herdr").orElseThrow().endpoint());

    now.set(3_000L);
    loop.tick();
    assertEquals(3, fixture.createAttempts.get());
    loop.close();
  }

  private static WiringFixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    List<FakePlugin> plugins = new ArrayList<>();
    AtomicInteger createAttempts = new AtomicInteger();
    AtomicInteger failOnCreate = new AtomicInteger(-1);
    boolean[] prototype = {true};
    registry.registerFactory(() -> {
      if (prototype[0]) {
        prototype[0] = false;
        return new FakePlugin(TunnelProvider.CLOUDFLARE_QUICK, "https://prototype.example");
      }
      int attempt = createAttempts.incrementAndGet();
      if (attempt == failOnCreate.get()) {
        throw new IllegalStateException("network restart failed");
      }
      FakePlugin plugin =
          new FakePlugin(TunnelProvider.CLOUDFLARE_QUICK, "https://tunnel-" + attempt + ".example");
      plugins.add(plugin);
      return plugin;
    });
    FakeProbe probe = new FakeProbe();
    RouterHandler router = new RouterHandler(database, TOKEN::equals, registry, probe);
    return new WiringFixture(router, probe, plugins, createAttempts, failOnCreate);
  }

  private static LocalInterface wifi(String address) {
    return new LocalInterface(InterfaceKind.WIFI, "wlan0", List.of(address));
  }

  private static final class WiringFixture {
    final RouterHandler router;
    final FakeProbe probe;
    final List<FakePlugin> plugins;
    final AtomicInteger createAttempts;
    final AtomicInteger failOnCreate;

    WiringFixture(
        RouterHandler router,
        FakeProbe probe,
        List<FakePlugin> plugins,
        AtomicInteger createAttempts,
        AtomicInteger failOnCreate) {
      this.router = router;
      this.probe = probe;
      this.plugins = plugins;
      this.createAttempts = createAttempts;
      this.failOnCreate = failOnCreate;
    }

    FakePlugin plugin(int index) {
      return plugins.get(index);
    }
  }

  private static final class FakeProbe implements TunnelHealthProbe {
    private final Set<String> unhealthy = new java.util.HashSet<>();

    void markUnhealthy(String address) {
      unhealthy.add(address);
    }

    @Override
    public boolean isHealthy(String address) {
      return !unhealthy.contains(address);
    }
  }

  private static final class FakePlugin implements TunnelProviderPlugin {
    private final TunnelProvider id;
    private final String address;
    private final TunnelCapabilities capabilities =
        new TunnelCapabilities(
            EnumSet.of(TunnelProtocol.HTTP),
            AddressShape.PUBLIC_URL,
            Optional.empty(),
            false,
            false,
            Set.of(TunnelAuth.NONE),
            RunnerRequirement.binary("cloudflared"),
            "test provider");
    private EndpointHealth health = EndpointHealth.UNKNOWN;
    private int stopCount;

    FakePlugin(TunnelProvider id, String address) {
      this.id = id;
      this.address = address;
    }

    int stopCount() {
      return stopCount;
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
      health = EndpointHealth.HEALTHY;
      return new TunnelEndpoint(id, address, Optional.empty());
    }

    @Override
    public EndpointHealth health() {
      return health;
    }

    @Override
    public void stop() {
      stopCount++;
      health = EndpointHealth.UNKNOWN;
    }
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
