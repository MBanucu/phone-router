package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.handover.HandoverCoordinator;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** JVM tests for supervisor and rotation failure listeners feeding safe alert codes. */
public final class TunnelFailureListenerTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-tunnel-failure-listener-test");
    try {
      startFailureNotifiesListenerAndIsolatesThrowingListener(directory.resolve("start.db"));
      rotationFailureNotifiesListener(directory.resolve("rotation.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS TunnelFailureListenerTest");
  }

  private static void startFailureNotifiesListenerAndIsolatesThrowingListener(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.registry.register(new FailingPlugin());
    List<String> failures = new ArrayList<>();
    fixture.supervisor.addFailureListener((service, reason) -> {
      throw new IllegalStateException("listener boom");
    });
    fixture.supervisor.addFailureListener(
        (service, reason) -> failures.add(service + ":" + reason));

    try {
      fixture.supervisor.start(managed("herdr", 7681));
      throw new AssertionError("start should fail");
    } catch (IllegalStateException expected) {
      if (!expected.getMessage().contains("provider down")) {
        throw new AssertionError("unexpected start failure: " + expected.getMessage(), expected);
      }
    }

    assertEquals(List.of("herdr:tunnel-start"), failures);
  }

  private static void rotationFailureNotifiesListener(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.registry.registerFactory(() -> new ExpiringPlugin(fixture.clock.getAsLong()));
    fixture.supervisor.start(managed("herdr", 7681));
    fixture.endpoints.withdrawByService("herdr");
    List<String> failures = new ArrayList<>();
    fixture.rotationLoop.addFailureListener(
        (service, reason) -> failures.add(service + ":" + reason));

    try {
      fixture.rotationLoop.rotate("herdr", NOW + 102_000L);
      throw new AssertionError("rotation should fail without a current endpoint");
    } catch (IllegalStateException expected) {
      if (!expected.getMessage().contains("no current endpoint")) {
        throw new AssertionError("unexpected rotation failure: " + expected.getMessage(), expected);
      }
    }

    assertEquals(List.of("herdr:tunnel-rotation"), failures);
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    ProviderSelector selector =
        new ProviderSelector(registry, ProviderQuota.allAvailable(), new SqliteAuditDao(database));
    FixedClock clock = new FixedClock(NOW);
    TunnelSupervisor supervisor =
        new TunnelSupervisor(registry, selector, endpoints, clock, address -> true);
    HandoverCoordinator coordinator =
        new HandoverCoordinator(endpoints, new SqliteEventLog(database), new EventHub());
    TunnelRotationLoop rotationLoop = new TunnelRotationLoop(supervisor, coordinator, clock);
    return new Fixture(registry, endpoints, clock, supervisor, rotationLoop);
  }

  private static ManagedService managed(String service, int port) {
    return new ManagedService(
        service,
        port,
        new ProviderStrategy(
            List.of(TunnelProvider.CLOUDFLARE_QUICK),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static TunnelCapabilities providerCapabilities(Optional<Duration> lifetime) {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP),
        AddressShape.PUBLIC_URL,
        lifetime,
        lifetime.isPresent(),
        false,
        Set.of(TunnelAuth.NONE),
        RunnerRequirement.embedded(),
        "test provider");
  }

  private static final class Fixture {
    final TunnelProviderRegistry registry;
    final SqliteEndpointDao endpoints;
    final FixedClock clock;
    final TunnelSupervisor supervisor;
    final TunnelRotationLoop rotationLoop;

    Fixture(
        TunnelProviderRegistry registry,
        SqliteEndpointDao endpoints,
        FixedClock clock,
        TunnelSupervisor supervisor,
        TunnelRotationLoop rotationLoop) {
      this.registry = registry;
      this.endpoints = endpoints;
      this.clock = clock;
      this.supervisor = supervisor;
      this.rotationLoop = rotationLoop;
    }
  }

  private static final class FixedClock implements java.util.function.LongSupplier {
    private long now;

    FixedClock(long now) {
      this.now = now;
    }

    void set(long now) {
      this.now = now;
    }

    @Override
    public long getAsLong() {
      return now;
    }
  }

  private static final class FailingPlugin implements TunnelProviderPlugin {
    @Override
    public TunnelProvider id() {
      return TunnelProvider.CLOUDFLARE_QUICK;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return providerCapabilities(Optional.empty());
    }

    @Override
    public TunnelEndpoint start(int localPort) {
      throw new IllegalStateException("provider down");
    }

    @Override
    public EndpointHealth health() {
      return EndpointHealth.UNKNOWN;
    }

    @Override
    public void stop() {}
  }

  private static final class ExpiringPlugin implements TunnelProviderPlugin {
    private final long issuedAt;

    ExpiringPlugin(long issuedAt) {
      this.issuedAt = issuedAt;
    }

    @Override
    public TunnelProvider id() {
      return TunnelProvider.CLOUDFLARE_QUICK;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return providerCapabilities(Optional.of(Duration.ofMinutes(2)));
    }

    @Override
    public TunnelEndpoint start(int localPort) {
      return new TunnelEndpoint(
          TunnelProvider.CLOUDFLARE_QUICK,
          "https://cf.example",
          Optional.of(issuedAt + Duration.ofMinutes(2).toMillis()));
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

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
