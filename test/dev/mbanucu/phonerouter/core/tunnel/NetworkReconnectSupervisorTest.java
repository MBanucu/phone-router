package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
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

/** JVM tests for tunnel re-probe/restart on network changes. */
public final class NetworkReconnectSupervisorTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-network-reconnect-supervisor-test");
    try {
      reprobeRestartsOnlyUnhealthyTunnelAndLeavesHealthyAlone(directory.resolve("reprobe.db"));
      reprobeWithNoRunningTunnelsReturnsEmpty(directory.resolve("empty.db"));
      reprobePropagatesRestartFailureAfterOtherTunnels(directory.resolve("failure.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS NetworkReconnectSupervisorTest");
  }

  private static void reprobeRestartsOnlyUnhealthyTunnelAndLeavesHealthyAlone(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    Endpoint first =
        fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    Endpoint notes =
        fixture.supervisor.start(managed("notes", 9000, TunnelProvider.CLOUDFLARE_QUICK));
    assertEquals("https://t1.example", first.endpoint());
    assertEquals("https://t2.example", notes.endpoint());
    fixture.probe.clear();
    fixture.probe.markUnhealthy("https://t1.example");

    List<Endpoint> restarted = fixture.supervisor.reprobeAndRestartUnhealthy();

    assertEquals(1, restarted.size());
    Endpoint replacement = restarted.get(0);
    assertEquals("herdr", replacement.service());
    assertEquals(2L, replacement.generation());
    assertEquals("https://t3.example", replacement.endpoint());
    assertEquals(Optional.of(replacement), fixture.endpoints.findByService("herdr"));
    assertEquals(1, fixture.plugin(0).stopCount());
    assertEquals(0, fixture.plugin(1).stopCount());
    assertEquals(1L, fixture.endpoints.findByService("notes").orElseThrow().generation());
    assertEquals(
        List.of("https://t1.example", "https://t3.example", "https://t2.example"),
        fixture.probe.probedAddresses());
  }

  private static void reprobeWithNoRunningTunnelsReturnsEmpty(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    assertEquals(List.of(), fixture.supervisor.reprobeAndRestartUnhealthy());
    assertEquals(List.of(), fixture.probe.probedAddresses());
  }

  private static void reprobePropagatesRestartFailureAfterOtherTunnels(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.supervisor.start(managed("notes", 9000, TunnelProvider.CLOUDFLARE_QUICK));
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    fixture.probe.markUnhealthy("https://t2.example");
    fixture.failOnCreate.set(3);

    IllegalStateException error =
        assertThrows(IllegalStateException.class, fixture.supervisor::reprobeAndRestartUnhealthy);

    assertContains("restart exploded", error.getMessage());
    assertEquals(0, fixture.plugin(0).stopCount());
    assertEquals(1, fixture.plugin(1).stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
    assertEquals(1L, fixture.endpoints.findByService("notes").orElseThrow().generation());
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    List<FakePlugin> plugins = new ArrayList<>();
    AtomicInteger nextAddress = new AtomicInteger();
    AtomicInteger failOnCreate = new AtomicInteger(-1);
    boolean[] prototype = {true};
    registry.registerFactory(() -> {
      if (prototype[0]) {
        prototype[0] = false;
        return new FakePlugin(TunnelProvider.CLOUDFLARE_QUICK, "https://prototype.example");
      }
      int number = nextAddress.incrementAndGet();
      if (number == failOnCreate.get()) {
        throw new IllegalStateException("restart exploded");
      }
      FakePlugin plugin =
          new FakePlugin(TunnelProvider.CLOUDFLARE_QUICK, "https://t" + number + ".example");
      plugins.add(plugin);
      return plugin;
    });
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    SqliteAuditDao auditLog = new SqliteAuditDao(database);
    ProviderSelector selector =
        new ProviderSelector(registry, ProviderQuota.allAvailable(), auditLog);
    FakeProbe probe = new FakeProbe();
    TunnelSupervisor supervisor =
        new TunnelSupervisor(
            registry,
            selector,
            endpoints,
            () -> NOW,
            probe,
            service -> {},
            service -> ShortcutMode.AUTO);
    return new Fixture(supervisor, endpoints, probe, plugins, failOnCreate);
  }

  private static ManagedService managed(String service, int port, TunnelProvider provider) {
    return new ManagedService(
        service,
        port,
        new ProviderStrategy(
            List.of(provider),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static final class Fixture {
    final TunnelSupervisor supervisor;
    final SqliteEndpointDao endpoints;
    final FakeProbe probe;
    final List<FakePlugin> plugins;
    final AtomicInteger failOnCreate;

    Fixture(
        TunnelSupervisor supervisor,
        SqliteEndpointDao endpoints,
        FakeProbe probe,
        List<FakePlugin> plugins,
        AtomicInteger failOnCreate) {
      this.supervisor = supervisor;
      this.endpoints = endpoints;
      this.probe = probe;
      this.plugins = plugins;
      this.failOnCreate = failOnCreate;
    }

    FakePlugin plugin(int index) {
      return plugins.get(index);
    }
  }

  private static final class FakeProbe implements TunnelHealthProbe {
    private final Set<String> unhealthy = new java.util.HashSet<>();
    private final List<String> probed = new ArrayList<>();

    void markUnhealthy(String address) {
      unhealthy.add(address);
    }

    void clear() {
      probed.clear();
    }

    List<String> probedAddresses() {
      return List.copyOf(probed);
    }

    @Override
    public boolean isHealthy(String address) {
      probed.add(address);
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
