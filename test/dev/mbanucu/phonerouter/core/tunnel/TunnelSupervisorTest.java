package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** JVM tests for the phone-managed tunnel supervisor and endpoint registration. */
public final class TunnelSupervisorTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long PROVIDER_EXPIRES_AT = NOW + 3_600_000L;
  private static final long DEFAULT_EXPIRES_AT = NOW + 24L * 60L * 60L * 1000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-supervisor-test");
    try {
      startSelectsProviderAndRegistersEndpoint(directory.resolve("start.db"));
      tcpEndpointStartsViaSupervisorWithTcpRunner(directory.resolve("tcp.db"));
      startWithoutProviderExpiryUsesDefaultWindow(directory.resolve("default-window.db"));
      startWithAutoStrategyPicksRegisteredProvider(directory.resolve("auto.db"));
      startFailsWhenNoProviderIsViable(directory.resolve("no-provider.db"));
      startFailureStopsPluginAndLeavesNoEndpoint(directory.resolve("start-failure.db"));
      startFailsOverToNextProviderOnSpawnFailure(directory.resolve("spawn-failover.db"));
      startFailsOverToNextProviderWhenFirstEndpointIsUnhealthy(
          directory.resolve("health-failover.db"));
      startFailsWhenEveryViableProviderFails(directory.resolve("all-fail.db"));
      unhealthyNewEndpointNeverBecomesPrimary(directory.resolve("unhealthy.db"));
      startRejectsSecondTunnelForSameService(directory.resolve("duplicate.db"));
      restartStopsOldPluginAndAdvancesGeneration(directory.resolve("restart.db"));
      restartFailureWithdrawsEndpoint(directory.resolve("restart-failure.db"));
      stopStopsPluginAndWithdrawsEndpoint(directory.resolve("stop.db"));
      stopAllStopsEveryActiveTunnel(directory.resolve("stop-all.db"));
      failoverOnEarlyDeathStartsNextProviderKeepingServiceName(directory.resolve("early-death.db"));
      failoverUnhealthyLeavesHealthyTunnelsAlone(directory.resolve("healthy-sweep.db"));
      monitorFailsOverUnhealthyTunnelAutomatically(directory.resolve("monitor.db"));
      failoverWithNoNextProviderWithdrawsEndpoint(directory.resolve("no-next.db"));
      failoverWhenNextProviderAlsoFailsWithdrawsEndpoint(directory.resolve("next-fails.db"));
      failoverUnhealthyPropagatesFailure(directory.resolve("sweep-failure.db"));
      failoverRejectsUnknownService(directory.resolve("unknown-service.db"));
      localOnlyShortcutModeRejectsStartAndStopsRunningTunnel(directory.resolve("shortcut-mode.db"));
      monitoringRejectsInvalidIntervalAndStops(directory.resolve("monitor-lifecycle.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS TunnelSupervisorTest");
  }

  private static void startSelectsProviderAndRegistersEndpoint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());

    Endpoint endpoint =
        fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));

    assertEquals(7681, cloudflare.startedPort());
    assertEquals(
        new Endpoint(
            "herdr",
            "phone",
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelOwner.SUPERVISED,
            cloudflare.address(),
            1L,
            NOW,
            PROVIDER_EXPIRES_AT,
            EndpointHealth.HEALTHY,
            PROVIDER_EXPIRES_AT,
            Optional.empty(),
            List.of()),
        endpoint);
    assertEquals(Optional.of(endpoint), fixture.endpoints.findByService("herdr"));
  }

  private static void tcpEndpointStartsViaSupervisorWithTcpRunner(Path databaseFile)
      throws IOException {
    try (java.net.ServerSocket listener =
        new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
      Fixture fixture =
          fixtureWithHealthProbe(
              databaseFile, new HttpTunnelHealthProbe(Duration.ofMillis(500), Duration.ZERO, 1));
      FakePlugin http =
          fixture.registerFactory(
              TunnelProvider.PINGGY,
              pinggyProtocolCapabilities(TunnelProtocol.HTTP),
              "https://http.a.pinggy.link");
      FakePlugin tcp =
          fixture.registerFactory(
              TunnelProvider.PINGGY,
              pinggyProtocolCapabilities(TunnelProtocol.TCP),
              "tcp://127.0.0.1:" + listener.getLocalPort());
      ManagedService service =
          new ManagedService(
              "ssh",
              22,
              new ProviderStrategy(
                  List.of(TunnelProvider.PINGGY),
                  new ProviderConstraints(TunnelProtocol.TCP, Optional.empty(), false)));

      Endpoint endpoint = fixture.supervisor.start(service);

      assertEquals(TunnelProvider.PINGGY, endpoint.provider());
      assertEquals(tcp.address(), endpoint.endpoint());
      assertEquals(22, tcp.startedPort());
      assertEquals(0, http.startedPort());
      assertEquals(Optional.of(endpoint), fixture.endpoints.findByService("ssh"));
      fixture.supervisor.stopAll();
    }
  }

  private static void localOnlyShortcutModeRejectsStartAndStopsRunningTunnel(Path databaseFile) {
    AtomicReference<ShortcutMode> mode = new AtomicReference<>(ShortcutMode.LOCAL_ONLY);
    Fixture fixture = fixtureWithShortcutMode(databaseFile, service -> mode.get());
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    ManagedService service = managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK);

    IllegalStateException denied =
        assertThrows(IllegalStateException.class, () -> fixture.supervisor.start(service));

    assertContains("local-only", denied.getMessage());
    assertEquals(0, cloudflare.startedPort());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));

    mode.set(ShortcutMode.AUTO);
    fixture.supervisor.start(service);
    mode.set(ShortcutMode.LOCAL_ONLY);

    assertEquals(1, fixture.supervisor.stopDisallowedTunnels());
    assertEquals(1, cloudflare.stopCount());
    assertEquals(List.of(), fixture.supervisor.activeServices());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void startWithoutProviderExpiryUsesDefaultWindow(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    cloudflare.expiresAt(Optional.empty());

    Endpoint endpoint =
        fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));

    assertEquals(DEFAULT_EXPIRES_AT, endpoint.expiresAt());
    assertEquals(DEFAULT_EXPIRES_AT, endpoint.leaseExpiresAt());
    assertEquals(List.of(), endpoint.candidates());
  }

  private static void startWithAutoStrategyPicksRegisteredProvider(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    ManagedService auto =
        new ManagedService(
            "api",
            9000,
            ProviderStrategy.auto(
                new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));

    Endpoint endpoint = fixture.supervisor.start(auto);

    assertEquals(TunnelProvider.CLOUDFLARE_QUICK, endpoint.provider());
  }

  private static void startFailsWhenNoProviderIsViable(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin pinggy = fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    pinggy.setHealth(EndpointHealth.UNHEALTHY);

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class,
            () -> fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.PINGGY)));

    assertContains("no viable tunnel provider", error.getMessage());
    assertContains("unhealthy", error.getMessage());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void startFailureStopsPluginAndLeavesNoEndpoint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    cloudflare.failStart(new TunnelBinaryMissingException("cloudflared", "install it"));

    RuntimeException error =
        assertThrows(
            RuntimeException.class,
            () ->
                fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK)));

    assertContains("cloudflared", error.getMessage());
    assertEquals(1, cloudflare.stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void startFailsOverToNextProviderOnSpawnFailure(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    FakePlugin pinggy = fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    cloudflare.failStart(new TunnelBinaryMissingException("cloudflared", "install it"));

    Endpoint endpoint =
        fixture.supervisor.start(
            managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY));

    assertEquals(TunnelProvider.PINGGY, endpoint.provider());
    assertEquals("herdr", endpoint.service());
    assertEquals(pinggy.address(), endpoint.endpoint());
    assertEquals(7681, pinggy.startedPort());
    assertEquals(1, cloudflare.stopCount());
    assertEquals(Optional.of(endpoint), fixture.endpoints.findByService("herdr"));
  }

  private static void startFailsOverToNextProviderWhenFirstEndpointIsUnhealthy(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    FakePlugin pinggy = fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.fakeProbe().unhealthyAddress(cloudflare.address());

    Endpoint endpoint =
        fixture.supervisor.start(
            managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY));

    assertEquals(TunnelProvider.PINGGY, endpoint.provider());
    assertEquals(pinggy.address(), endpoint.endpoint());
    assertEquals(1, cloudflare.stopCount());
    assertEquals(Optional.of(endpoint), fixture.endpoints.findByService("herdr"));
  }

  private static void startFailsWhenEveryViableProviderFails(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    FakePlugin pinggy = fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    cloudflare.failStart(new TunnelStartupException("cloudflared exited"));
    pinggy.failStart(new TunnelStartupException("ssh exited"));

    RuntimeException error =
        assertThrows(
            RuntimeException.class,
            () ->
                fixture.supervisor.start(
                    managed(
                        "herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY)));

    assertContains("cloudflare-quick", error.getMessage());
    assertContains("pinggy", error.getMessage());
    assertContains("cloudflared exited", error.getMessage());
    assertContains("ssh exited", error.getMessage());
    assertEquals(1, cloudflare.stopCount());
    assertEquals(1, pinggy.stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void unhealthyNewEndpointNeverBecomesPrimary(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    Endpoint current =
        fixture.endpoints.flip(
            new Endpoint(
                "herdr",
                "phone",
                TunnelProvider.CLOUDFLARE_QUICK,
                TunnelOwner.SUPERVISED,
                "https://current.trycloudflare.com",
                1L,
                NOW - 1_000L,
                PROVIDER_EXPIRES_AT,
                EndpointHealth.HEALTHY,
                PROVIDER_EXPIRES_AT,
                Optional.empty(),
                List.of()));
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    cloudflare.address("https://unhealthy.trycloudflare.com");
    fixture.fakeProbe().healthy(false);

    TunnelUnhealthyException error =
        assertThrows(
            TunnelUnhealthyException.class,
            () ->
                fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK)));

    assertContains("unhealthy.trycloudflare.com", error.getMessage());
    assertEquals(cloudflare.address(), fixture.fakeProbe().lastAddress());
    assertEquals(1, cloudflare.stopCount());
    assertEquals(Optional.of(current), fixture.endpoints.findByService("herdr"));
  }

  private static void startRejectsSecondTunnelForSameService(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    ManagedService config = managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK);
    fixture.supervisor.start(config);

    IllegalStateException error =
        assertThrows(IllegalStateException.class, () -> fixture.supervisor.start(config));

    assertContains("already running", error.getMessage());
    assertEquals(
        Optional.of(1L), fixture.endpoints.findByService("herdr").map(Endpoint::generation));
  }

  private static void restartStopsOldPluginAndAdvancesGeneration(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    ManagedService first = managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK);
    Endpoint firstEndpoint = fixture.supervisor.start(first);
    cloudflare.address("https://second.trycloudflare.com");

    Endpoint restarted =
        fixture.supervisor.restart(managed("herdr", 7682, TunnelProvider.CLOUDFLARE_QUICK));

    assertEquals(1, cloudflare.stopCount());
    assertEquals(7682, cloudflare.startedPort());
    assertEquals(2L, restarted.generation());
    assertEquals("https://second.trycloudflare.com", restarted.endpoint());
    if (firstEndpoint.generation() != 1L) {
      throw new AssertionError("expected first generation 1");
    }
    assertEquals(Optional.of(restarted), fixture.endpoints.findByService("herdr"));
  }

  private static void restartFailureWithdrawsEndpoint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    cloudflare.failStart(new TunnelStartupException("cloudflared exited"));

    RuntimeException error =
        assertThrows(
            RuntimeException.class,
            () ->
                fixture.supervisor.restart(
                    managed("herdr", 7682, TunnelProvider.CLOUDFLARE_QUICK)));

    assertContains("cloudflared exited", error.getMessage());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void stopStopsPluginAndWithdrawsEndpoint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));

    fixture.supervisor.stop("herdr");

    assertEquals(1, cloudflare.stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
    fixture.supervisor.stop("herdr");
  }

  private static void stopAllStopsEveryActiveTunnel(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    FakePlugin pinggy = fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.supervisor.start(managed("site", 8080, TunnelProvider.CLOUDFLARE_QUICK));
    fixture.supervisor.start(managed("api", 9000, TunnelProvider.PINGGY));

    fixture.supervisor.stopAll();

    assertEquals(1, cloudflare.stopCount());
    assertEquals(1, pinggy.stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("site"));
    assertEquals(Optional.empty(), fixture.endpoints.findByService("api"));
  }

  private static void failoverOnEarlyDeathStartsNextProviderKeepingServiceName(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    FakePlugin pinggy = fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    Endpoint first =
        fixture.supervisor.start(
            managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY));
    cloudflare.setHealth(EndpointHealth.UNHEALTHY);

    Endpoint replacement = fixture.supervisor.failover("herdr");

    assertEquals(1L, first.generation());
    assertEquals("herdr", replacement.service());
    assertEquals(TunnelProvider.PINGGY, replacement.provider());
    assertEquals(2L, replacement.generation());
    assertEquals(pinggy.address(), replacement.endpoint());
    assertEquals(7681, pinggy.startedPort());
    assertEquals(1, cloudflare.stopCount());
    assertEquals(Optional.of(replacement), fixture.endpoints.findByService("herdr"));
  }

  private static void failoverUnhealthyLeavesHealthyTunnelsAlone(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    Endpoint first =
        fixture.supervisor.start(
            managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY));

    List<Endpoint> replaced = fixture.supervisor.failoverUnhealthy();

    assertEquals(List.of(), replaced);
    assertEquals(0, cloudflare.stopCount());
    assertEquals(Optional.of(first), fixture.endpoints.findByService("herdr"));
  }

  private static void monitorFailsOverUnhealthyTunnelAutomatically(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.supervisor.start(
        managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY));
    fixture.supervisor.startMonitoring(Duration.ofMillis(10));
    cloudflare.setHealth(EndpointHealth.UNHEALTHY);
    try {
      assertTrue(
          waitUntil(() -> {
            synchronized (fixture.supervisor) {
              return fixture
                  .endpoints
                  .findByService("herdr")
                  .map(endpoint ->
                      endpoint.provider() == TunnelProvider.PINGGY
                          && endpoint.generation() == 2L
                          && "herdr".equals(endpoint.service()))
                  .orElse(false);
            }
          }),
          "monitor fails over dead tunnel to next provider");
    } finally {
      fixture.supervisor.stopMonitoring();
    }
  }

  private static void failoverWithNoNextProviderWithdrawsEndpoint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    cloudflare.setHealth(EndpointHealth.UNHEALTHY);

    IllegalStateException error =
        assertThrows(IllegalStateException.class, () -> fixture.supervisor.failover("herdr"));

    assertContains("no failover tunnel provider", error.getMessage());
    assertContains("cloudflare-quick", error.getMessage());
    assertEquals(1, cloudflare.stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void failoverWhenNextProviderAlsoFailsWithdrawsEndpoint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    FakePlugin pinggy = fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.supervisor.start(
        managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY));
    cloudflare.setHealth(EndpointHealth.UNHEALTHY);
    pinggy.failStart(new TunnelStartupException("pinggy exited"));

    RuntimeException error =
        assertThrows(RuntimeException.class, () -> fixture.supervisor.failover("herdr"));

    assertContains("pinggy exited", error.getMessage());
    assertEquals(1, pinggy.stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void failoverUnhealthyPropagatesFailure(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakePlugin cloudflare =
        fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareCapabilities());
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    cloudflare.setHealth(EndpointHealth.UNHEALTHY);

    IllegalStateException error =
        assertThrows(IllegalStateException.class, fixture.supervisor::failoverUnhealthy);

    assertContains("no failover tunnel provider", error.getMessage());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void failoverRejectsUnknownService(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    assertThrows(IllegalArgumentException.class, () -> fixture.supervisor.failover(" "));
    IllegalStateException error =
        assertThrows(IllegalStateException.class, () -> fixture.supervisor.failover("missing"));
    assertContains("no running tunnel", error.getMessage());
  }

  private static void monitoringRejectsInvalidIntervalAndStops(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    assertThrows(IllegalArgumentException.class, () -> fixture.supervisor.startMonitoring(null));
    assertThrows(
        IllegalArgumentException.class, () -> fixture.supervisor.startMonitoring(Duration.ZERO));
    fixture.supervisor.startMonitoring(Duration.ofMillis(10));
    fixture.supervisor.startMonitoring(Duration.ofMillis(10));
    fixture.supervisor.stopMonitoring();
    fixture.supervisor.stopMonitoring();
  }

  private static boolean waitUntil(BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) {
        return true;
      }
      try {
        Thread.sleep(10);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return condition.getAsBoolean();
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static ManagedService managed(String service, int port, TunnelProvider... providers) {
    return new ManagedService(
        service,
        port,
        new ProviderStrategy(
            List.of(providers),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static Fixture fixture(Path databaseFile) {
    return fixtureWithHealthProbe(databaseFile, new FakeHealthProbe());
  }

  private static Fixture fixtureWithHealthProbe(Path databaseFile, TunnelHealthProbe healthProbe) {
    return fixture(databaseFile, healthProbe, service -> ShortcutMode.AUTO);
  }

  private static Fixture fixtureWithShortcutMode(
      Path databaseFile, Function<String, ShortcutMode> modes) {
    return fixture(databaseFile, new FakeHealthProbe(), modes);
  }

  private static Fixture fixture(
      Path databaseFile, TunnelHealthProbe healthProbe, Function<String, ShortcutMode> modes) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    SqliteAuditDao auditLog = new SqliteAuditDao(database);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    ProviderSelector selector =
        new ProviderSelector(registry, ProviderQuota.allAvailable(), auditLog);
    TunnelSupervisor supervisor =
        new TunnelSupervisor(
            registry, selector, endpoints, () -> NOW, healthProbe, service -> {}, modes);
    return new Fixture(registry, endpoints, supervisor, healthProbe);
  }

  private static TunnelCapabilities cloudflareCapabilities() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP),
        AddressShape.PUBLIC_URL,
        Optional.empty(),
        false,
        false,
        Set.of(TunnelAuth.NONE),
        RunnerRequirement.binary("cloudflared"),
        "no account, random trycloudflare.com name");
  }

  private static TunnelCapabilities pinggyCapabilities() {
    return pinggyProtocolCapabilities(TunnelProtocol.HTTP);
  }

  private static TunnelCapabilities pinggyProtocolCapabilities(TunnelProtocol protocol) {
    return new TunnelCapabilities(
        EnumSet.of(protocol),
        AddressShape.PUBLIC_URL,
        Optional.of(java.time.Duration.ofMinutes(60)),
        true,
        true,
        Set.of(TunnelAuth.SSH_KEY),
        RunnerRequirement.ssh(),
        "60 min free");
  }

  private static final class Fixture {
    final TunnelProviderRegistry registry;
    final SqliteEndpointDao endpoints;
    final TunnelSupervisor supervisor;
    final TunnelHealthProbe probe;

    Fixture(
        TunnelProviderRegistry registry,
        SqliteEndpointDao endpoints,
        TunnelSupervisor supervisor,
        TunnelHealthProbe probe) {
      this.registry = registry;
      this.endpoints = endpoints;
      this.supervisor = supervisor;
      this.probe = probe;
    }

    FakeHealthProbe fakeProbe() {
      return (FakeHealthProbe) probe;
    }

    FakePlugin register(TunnelProvider id, TunnelCapabilities capabilities) {
      FakePlugin plugin = new FakePlugin(id, capabilities);
      registry.register(plugin);
      return plugin;
    }

    FakePlugin registerFactory(TunnelProvider id, TunnelCapabilities capabilities, String address) {
      FakePlugin plugin = new FakePlugin(id, capabilities);
      plugin.address(address);
      registry.registerFactory(() -> plugin);
      return plugin;
    }
  }

  private static final class FakeHealthProbe implements TunnelHealthProbe {
    private boolean healthy = true;
    private final Set<String> unhealthyAddresses = new java.util.HashSet<>();
    private String lastAddress;

    void healthy(boolean healthy) {
      this.healthy = healthy;
    }

    void unhealthyAddress(String address) {
      unhealthyAddresses.add(address);
    }

    String lastAddress() {
      return lastAddress;
    }

    @Override
    public boolean isHealthy(String address) {
      lastAddress = address;
      return healthy && !unhealthyAddresses.contains(address);
    }
  }

  private static final class FakePlugin implements TunnelProviderPlugin {
    private final TunnelProvider id;
    private final TunnelCapabilities capabilities;
    private volatile EndpointHealth health = EndpointHealth.UNKNOWN;
    private Optional<Long> expiresAt = Optional.of(PROVIDER_EXPIRES_AT);
    private String address;
    private volatile int startedPort;
    private volatile int stopCount;
    private RuntimeException startFailure;

    FakePlugin(TunnelProvider id, TunnelCapabilities capabilities) {
      this.id = id;
      this.capabilities = capabilities;
      this.address = "https://" + id.wireValue() + ".example";
    }

    void setHealth(EndpointHealth health) {
      this.health = health;
    }

    void expiresAt(Optional<Long> expiresAt) {
      this.expiresAt = expiresAt;
    }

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

    String address() {
      return address;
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
      if (startFailure != null) {
        throw startFailure;
      }
      startedPort = localPort;
      health = EndpointHealth.HEALTHY;
      return new TunnelEndpoint(id, address, expiresAt);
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
