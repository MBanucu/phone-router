package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.handover.EndpointAck;
import dev.mbanucu.phonerouter.core.handover.HandoverCoordinator;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for the supervised tunnel rotation loop. */
public final class TunnelRotationLoopTest {
  private static final long STARTED_AT = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-rotation-loop-test");
    try {
      forcedTwoMinuteLifetimeAcquiresAtEightyFivePercentAndRetiresOverlap(
          directory.resolve("two-minute.db"));
      rotationWaitsForRequiredAckAndDrainGraceBeforeRetiring(directory.resolve("ack-barrier.db"));
      missingAckRetiresAtDeadline(directory.resolve("deadline.db"));
      unhealthyReplacementKeepsOldPrimaryRunning(directory.resolve("unhealthy-replacement.db"));
      handoverFailureStopsReplacementAndKeepsOld(directory.resolve("handover-failure.db"));
      providerWithoutFixedLifetimeNeverRotates(directory.resolve("no-lifetime.db"));
      stopDuringHandoverStopsCurrentAndRetiringTunnels(directory.resolve("stop.db"));
      rotateUnknownServiceReturnsFalse(directory.resolve("unknown.db"));
      rotationFailureBacksOffAndOtherServicesStillRotate(directory.resolve("backoff.db"));
      rotationAbortsAndCleansUpWhenStoppedDuringAcquire(directory.resolve("race.db"));
      runningTunnelLeaseIsRenewedBeforeExpiry(directory.resolve("renew.db"));
      leakRotateAllRotatesEveryActiveTunnelAndRetiresOldImmediately(
          directory.resolve("leak-all.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS TunnelRotationLoopTest");
  }

  private static void forcedTwoMinuteLifetimeAcquiresAtEightyFivePercentAndRetiresOverlap(
      Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(
            TunnelProvider.CLOUDFLARE_QUICK, Optional.of(Duration.ofMinutes(2)));
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    FakePlugin oldPlugin = factory.startedPlugins().get(0);

    assertEquals(Optional.of(STARTED_AT + 102_000L), fixture.supervisor.rotationDueAt("herdr"));

    fixture.clock.set(STARTED_AT + 101_999L);
    assertEquals(List.of(), fixture.loop.rotateDue(fixture.clock.getAsLong()));
    assertEquals(0, oldPlugin.stopCount());
    assertEquals(1L, fixture.endpoints.findByService("herdr").orElseThrow().generation());

    fixture.clock.set(STARTED_AT + 102_000L);
    assertEquals(List.of("herdr"), fixture.loop.rotateDue(fixture.clock.getAsLong()));

    List<FakePlugin> startedPlugins = factory.startedPlugins();
    assertEquals(2, startedPlugins.size());
    FakePlugin newPlugin = startedPlugins.get(1);
    assertEquals(7681, newPlugin.startedPort());
    assertEquals(0, oldPlugin.stopCount());
    Endpoint rotated = fixture.endpoints.findByService("herdr").orElseThrow();
    assertEquals(2L, rotated.generation());
    assertEquals(newPlugin.address(), rotated.endpoint());
    assertEquals(Optional.of(oldPlugin.address()), rotated.fallback());
    assertEquals(STARTED_AT + 102_000L, rotated.issuedAt());
    assertEquals(STARTED_AT + 222_000L, rotated.expiresAt());

    fixture.loop.tick(STARTED_AT + 102_001L);

    assertEquals(1, oldPlugin.stopCount());
    assertEquals(0, newPlugin.stopCount());
    assertEquals(
        Optional.empty(), fixture.endpoints.findByService("herdr").orElseThrow().fallback());
    assertEquals(Optional.of(STARTED_AT + 204_000L), fixture.supervisor.rotationDueAt("herdr"));
  }

  private static void rotationWaitsForRequiredAckAndDrainGraceBeforeRetiring(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(TunnelProvider.PINGGY, Optional.of(Duration.ofMinutes(10)));
    List<String> events = new CopyOnWriteArrayList<>();
    EventHub.Subscription subscriber = fixture.hub.subscribe(Set.of("herdr"), events::add);
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.PINGGY));
    FakePlugin oldPlugin = factory.startedPlugins().get(0);
    events.clear();

    long dueAt = STARTED_AT + 510_000L;
    fixture.clock.set(dueAt);
    assertEquals(List.of("herdr"), fixture.loop.rotateDue(dueAt));

    assertEquals(1, events.size());
    JsonObject changed = JsonObject.parse(events.get(0));
    assertEquals("endpoint.changed", changed.requireString("type"));
    assertEquals("rotation", changed.requireString("reason"));
    assertEquals(true, changed.optionalBoolean("ackRequired").orElse(false));
    assertEquals(dueAt + 30_000L, changed.requireLong("ackDeadline"));
    String handoverId = changed.requireString("handoverId");
    assertEquals(
        Optional.of(oldPlugin.address()),
        fixture.endpoints.findByService("herdr").orElseThrow().fallback());
    assertEquals(0, oldPlugin.stopCount());

    long ackAt = dueAt + 1_000L;
    fixture.coordinator.acknowledge(
        subscriber.id(), new EndpointAck(handoverId, "herdr", 0), ackAt);
    fixture.loop.tick(ackAt + 4_999L);
    assertEquals(0, oldPlugin.stopCount());

    fixture.loop.tick(ackAt + 5_000L);

    assertEquals(1, oldPlugin.stopCount());
    assertEquals(
        Optional.empty(), fixture.endpoints.findByService("herdr").orElseThrow().fallback());
    assertEquals(2L, fixture.endpoints.findByService("herdr").orElseThrow().generation());
    assertEquals(2, events.size());
    JsonObject retired = JsonObject.parse(events.get(1));
    assertEquals("endpoint.retired", retired.requireString("type"));
    assertEquals(handoverId, retired.requireString("handoverId"));
    assertEquals("rotation", retired.requireString("reason"));
  }

  private static void missingAckRetiresAtDeadline(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(TunnelProvider.PINGGY, Optional.of(Duration.ofMinutes(10)));
    List<String> events = new CopyOnWriteArrayList<>();
    EventHub.Subscription subscriber = fixture.hub.subscribe(Set.of("herdr"), events::add);
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.PINGGY));
    FakePlugin oldPlugin = factory.startedPlugins().get(0);
    events.clear();

    long dueAt = STARTED_AT + 510_000L;
    fixture.clock.set(dueAt);
    fixture.loop.rotateDue(dueAt);
    String handoverId = JsonObject.parse(events.get(0)).requireString("handoverId");
    long deadline = dueAt + 30_000L;

    fixture.loop.tick(deadline - 1L);
    assertEquals(0, oldPlugin.stopCount());

    fixture.loop.tick(deadline);

    assertEquals(1, oldPlugin.stopCount());
    JsonObject retired = JsonObject.parse(events.get(1));
    assertEquals("endpoint.retired", retired.requireString("type"));
    assertEquals(handoverId, retired.requireString("handoverId"));
    assertEquals(List.of(subscriber.id()), retired.requireStringList("missingSubscribers"));
  }

  private static void unhealthyReplacementKeepsOldPrimaryRunning(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(
            TunnelProvider.CLOUDFLARE_QUICK, Optional.of(Duration.ofMinutes(2)));
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    FakePlugin oldPlugin = factory.startedPlugins().get(0);
    fixture.probe.healthy(false);

    fixture.clock.set(STARTED_AT + 102_000L);
    TunnelUnhealthyException error =
        assertThrows(
            TunnelUnhealthyException.class,
            () -> fixture.loop.rotate("herdr", fixture.clock.getAsLong()));

    List<FakePlugin> startedPlugins = factory.startedPlugins();
    assertEquals(2, startedPlugins.size());
    assertContains(startedPlugins.get(1).address(), error.getMessage());
    assertEquals(1, startedPlugins.get(1).stopCount());
    assertEquals(0, oldPlugin.stopCount());
    Endpoint unchanged = fixture.endpoints.findByService("herdr").orElseThrow();
    assertEquals(1L, unchanged.generation());
    assertEquals(oldPlugin.address(), unchanged.endpoint());
  }

  private static void handoverFailureStopsReplacementAndKeepsOld(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(
            TunnelProvider.CLOUDFLARE_QUICK, Optional.of(Duration.ofMinutes(2)));
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    FakePlugin oldPlugin = factory.startedPlugins().get(0);
    fixture.endpoints.withdrawByService("herdr");

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class, () -> fixture.loop.rotate("herdr", STARTED_AT + 102_000L));

    assertContains("no current endpoint", error.getMessage());
    List<FakePlugin> startedPlugins = factory.startedPlugins();
    assertEquals(2, startedPlugins.size());
    assertEquals(1, startedPlugins.get(1).stopCount());
    assertEquals(0, oldPlugin.stopCount());
    assertEquals(
        Optional.of(oldPlugin.address()),
        fixture.supervisor.activeEndpoint("herdr").map(Endpoint::endpoint));
  }

  private static void providerWithoutFixedLifetimeNeverRotates(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(TunnelProvider.CLOUDFLARE_QUICK, Optional.empty());
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    FakePlugin onlyPlugin = factory.startedPlugins().get(0);

    assertEquals(Optional.empty(), fixture.supervisor.rotationDueAt("herdr"));

    fixture.clock.set(STARTED_AT + Duration.ofHours(25).toMillis());
    assertEquals(List.of(), fixture.loop.rotateDue(fixture.clock.getAsLong()));

    assertEquals(1, factory.startedPlugins().size());
    assertEquals(0, onlyPlugin.stopCount());
    assertEquals(1L, fixture.endpoints.findByService("herdr").orElseThrow().generation());
  }

  private static void stopDuringHandoverStopsCurrentAndRetiringTunnels(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(TunnelProvider.PINGGY, Optional.of(Duration.ofMinutes(10)));
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.PINGGY));
    long dueAt = STARTED_AT + 510_000L;
    fixture.clock.set(dueAt);
    fixture.loop.rotateDue(dueAt);
    List<FakePlugin> startedPlugins = factory.startedPlugins();
    FakePlugin oldPlugin = startedPlugins.get(0);
    FakePlugin newPlugin = startedPlugins.get(1);
    assertEquals(0, oldPlugin.stopCount());

    fixture.supervisor.stop("herdr");

    assertEquals(1, oldPlugin.stopCount());
    assertEquals(1, newPlugin.stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
    fixture.loop.tick(dueAt + 600_000L);
    assertEquals(1, oldPlugin.stopCount());
  }

  private static void rotateUnknownServiceReturnsFalse(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    assertEquals(false, fixture.loop.rotate("missing", STARTED_AT));
  }

  private static void rotationFailureBacksOffAndOtherServicesStillRotate(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory failing =
        fixture.registerFactory(
            TunnelProvider.CLOUDFLARE_QUICK, Optional.of(Duration.ofMinutes(2)));
    FakeTunnelFactory healthy =
        fixture.registerFactory(TunnelProvider.PINGGY, Optional.of(Duration.ofMinutes(2)));
    fixture.supervisor.start(managed("broken", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    fixture.supervisor.start(managed("healthy", 7682, TunnelProvider.PINGGY));
    long dueAt = STARTED_AT + 102_000L;
    fixture.clock.set(dueAt);
    failing.failNextStart();

    assertEquals(List.of("healthy"), fixture.loop.rotateDue(dueAt));
    assertEquals(2, failing.startAttempts());
    assertEquals(2, healthy.startAttempts());
    assertEquals(1L, fixture.endpoints.findByService("broken").orElseThrow().generation());
    assertEquals(2L, fixture.endpoints.findByService("healthy").orElseThrow().generation());

    fixture.clock.set(dueAt + 1_000L);
    assertEquals(List.of(), fixture.loop.rotateDue(fixture.clock.getAsLong()));
    assertEquals(2, failing.startAttempts());

    fixture.clock.set(dueAt + 4_999L);
    assertEquals(List.of(), fixture.loop.rotateDue(fixture.clock.getAsLong()));
    assertEquals(2, failing.startAttempts());

    fixture.clock.set(dueAt + 5_000L);
    failing.failNextStart();
    assertEquals(List.of(), fixture.loop.rotateDue(fixture.clock.getAsLong()));
    assertEquals(3, failing.startAttempts());

    fixture.clock.set(dueAt + 14_999L);
    assertEquals(List.of(), fixture.loop.rotateDue(fixture.clock.getAsLong()));
    assertEquals(3, failing.startAttempts());

    fixture.clock.set(dueAt + 15_000L);
    assertEquals(List.of("broken"), fixture.loop.rotateDue(fixture.clock.getAsLong()));
    assertEquals(4, failing.startAttempts());
    assertEquals(2L, fixture.endpoints.findByService("broken").orElseThrow().generation());
  }

  private static void rotationAbortsAndCleansUpWhenStoppedDuringAcquire(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(
            TunnelProvider.CLOUDFLARE_QUICK, Optional.of(Duration.ofMinutes(2)));
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    factory.onNextStart(() -> fixture.supervisor.stop("herdr"));
    long dueAt = STARTED_AT + 102_000L;
    fixture.clock.set(dueAt);

    try {
      boolean rotated = fixture.loop.rotate("herdr", dueAt);
      assertTrue(!rotated, "rotation aborts when the service stops during acquisition");
    } catch (RuntimeException expected) {
      // Aborting with an exception is also safe as long as the replacement is cleaned up.
    }

    List<FakePlugin> started = factory.startedPlugins();
    assertEquals(2, started.size());
    assertEquals(1, started.get(0).stopCount());
    assertEquals(1, started.get(1).stopCount());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
    assertEquals(Optional.empty(), fixture.supervisor.activeEndpoint("herdr"));
  }

  private static void runningTunnelLeaseIsRenewedBeforeExpiry(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.registerFactory(TunnelProvider.CLOUDFLARE_QUICK, Optional.empty());
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    Endpoint initial = fixture.endpoints.findByService("herdr").orElseThrow();
    assertEquals(STARTED_AT + Duration.ofHours(24).toMillis(), initial.expiresAt());
    assertEquals(initial.expiresAt(), initial.leaseExpiresAt());

    long early = STARTED_AT + Duration.ofHours(1).toMillis();
    fixture.clock.set(early);
    fixture.loop.tick(early);
    assertEquals(initial, fixture.endpoints.findByService("herdr").orElseThrow());

    long renewAt = STARTED_AT + Duration.ofHours(13).toMillis();
    fixture.clock.set(renewAt);
    fixture.loop.tick(renewAt);

    Endpoint renewed = fixture.endpoints.findByService("herdr").orElseThrow();
    assertEquals(STARTED_AT + Duration.ofHours(13 + 24).toMillis(), renewed.expiresAt());
    assertEquals(renewed.expiresAt(), renewed.leaseExpiresAt());
    assertEquals(1L, renewed.generation());
    assertEquals(Optional.of(renewed), fixture.supervisor.activeEndpoint("herdr"));
  }

  private static void leakRotateAllRotatesEveryActiveTunnelAndRetiresOldImmediately(
      Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelFactory factory =
        fixture.registerFactory(
            TunnelProvider.CLOUDFLARE_QUICK, Optional.of(Duration.ofMinutes(10)));
    fixture.supervisor.start(managed("herdr", 7681, TunnelProvider.CLOUDFLARE_QUICK));
    fixture.supervisor.start(managed("mail", 7682, TunnelProvider.CLOUDFLARE_QUICK));
    List<FakePlugin> initial = factory.startedPlugins();
    FakePlugin oldHerdr = initial.get(0);
    FakePlugin oldMail = initial.get(1);
    long now = STARTED_AT + 1_000L;
    fixture.clock.set(now);

    List<String> rotated = fixture.loop.rotateAllOnLeak(now);

    assertEquals(List.of("herdr", "mail"), rotated);
    List<FakePlugin> all = factory.startedPlugins();
    assertEquals(4, all.size());
    FakePlugin newHerdr = all.get(2);
    FakePlugin newMail = all.get(3);
    assertEquals(7681, newHerdr.startedPort());
    assertEquals(7682, newMail.startedPort());
    assertEquals(1, oldHerdr.stopCount());
    assertEquals(1, oldMail.stopCount());
    assertEquals(0, newHerdr.stopCount());
    assertEquals(0, newMail.stopCount());
    Endpoint herdr = fixture.endpoints.findByService("herdr").orElseThrow();
    Endpoint mail = fixture.endpoints.findByService("mail").orElseThrow();
    assertEquals(2L, herdr.generation());
    assertEquals(2L, mail.generation());
    assertEquals(newHerdr.address(), herdr.endpoint());
    assertEquals(newMail.address(), mail.endpoint());
    assertEquals(Optional.empty(), herdr.fallback());
    assertEquals(Optional.empty(), mail.fallback());
  }

  private static ManagedService managed(String service, int port, TunnelProvider provider) {
    return new ManagedService(
        service,
        port,
        new ProviderStrategy(
            List.of(provider),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    Fixture fixture = new Fixture();
    fixture.clock = new FakeClock(STARTED_AT);
    fixture.hub = new EventHub();
    fixture.endpoints = new SqliteEndpointDao(database, fixture.hub);
    fixture.coordinator =
        new HandoverCoordinator(
            fixture.endpoints,
            new SqliteEventLog(database),
            fixture.hub,
            () -> "handover-" + fixture.handoverIds.incrementAndGet());
    fixture.registry = new TunnelProviderRegistry();
    ProviderSelector selector =
        new ProviderSelector(
            fixture.registry, ProviderQuota.allAvailable(), new SqliteAuditDao(database));
    fixture.probe = new FakeHealthProbe();
    fixture.supervisor =
        new TunnelSupervisor(
            fixture.registry, selector, fixture.endpoints, fixture.clock, fixture.probe);
    fixture.loop = new TunnelRotationLoop(fixture.supervisor, fixture.coordinator, fixture.clock);
    return fixture;
  }

  private static final class Fixture {
    FakeClock clock;
    EventHub hub;
    SqliteEndpointDao endpoints;
    HandoverCoordinator coordinator;
    TunnelProviderRegistry registry;
    FakeHealthProbe probe;
    TunnelSupervisor supervisor;
    TunnelRotationLoop loop;
    final AtomicInteger handoverIds = new AtomicInteger();

    FakeTunnelFactory registerFactory(TunnelProvider id, Optional<Duration> lifetime) {
      FakeTunnelFactory factory = new FakeTunnelFactory(id, lifetime, clock);
      registry.registerFactory(factory);
      return factory;
    }
  }

  private static final class FakeClock implements java.util.function.LongSupplier {
    private long now;

    FakeClock(long now) {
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

  private static final class FakeHealthProbe implements TunnelHealthProbe {
    private boolean healthy = true;

    void healthy(boolean healthy) {
      this.healthy = healthy;
    }

    @Override
    public boolean isHealthy(String address) {
      return healthy;
    }
  }

  private static final class FakeTunnelFactory implements TunnelProviderPluginFactory {
    private final TunnelProvider id;
    private final TunnelCapabilities capabilities;
    private final Optional<Duration> lifetime;
    private final FakeClock clock;
    private final List<FakePlugin> created = new ArrayList<>();
    private int addressSequence;
    private boolean failNextStart;
    private Runnable nextStartHook = () -> {};

    FakeTunnelFactory(TunnelProvider id, Optional<Duration> lifetime, FakeClock clock) {
      this.id = id;
      this.lifetime = lifetime;
      this.clock = clock;
      this.capabilities =
          new TunnelCapabilities(
              EnumSet.of(TunnelProtocol.HTTP),
              AddressShape.PUBLIC_URL,
              lifetime,
              lifetime.isPresent(),
              false,
              Set.of(TunnelAuth.NONE),
              RunnerRequirement.embedded(),
              "test provider");
    }

    @Override
    public TunnelProviderPlugin create() {
      addressSequence++;
      FakePlugin plugin =
          new FakePlugin(
              id,
              capabilities,
              lifetime,
              clock,
              "https://" + id.wireValue() + "-" + addressSequence + ".example",
              this);
      created.add(plugin);
      return plugin;
    }

    void failNextStart() {
      failNextStart = true;
    }

    void onNextStart(Runnable hook) {
      nextStartHook = hook;
    }

    boolean consumeFailure() {
      boolean fail = failNextStart;
      failNextStart = false;
      return fail;
    }

    Runnable consumeHook() {
      Runnable hook = nextStartHook;
      nextStartHook = () -> {};
      return hook;
    }

    int startAttempts() {
      return created.stream().mapToInt(FakePlugin::startCount).sum();
    }

    List<FakePlugin> startedPlugins() {
      return created.stream().filter(plugin -> plugin.startCount() > 0).toList();
    }
  }

  private static final class FakePlugin implements TunnelProviderPlugin {
    private final TunnelProvider id;
    private final TunnelCapabilities capabilities;
    private final Optional<Duration> lifetime;
    private final FakeClock clock;
    private final String address;
    private final FakeTunnelFactory factory;
    private EndpointHealth health = EndpointHealth.UNKNOWN;
    private int startedPort;
    private int startCount;
    private int stopCount;

    FakePlugin(
        TunnelProvider id,
        TunnelCapabilities capabilities,
        Optional<Duration> lifetime,
        FakeClock clock,
        String address,
        FakeTunnelFactory factory) {
      this.id = id;
      this.capabilities = capabilities;
      this.lifetime = lifetime;
      this.clock = clock;
      this.address = address;
      this.factory = factory;
    }

    String address() {
      return address;
    }

    int startedPort() {
      return startedPort;
    }

    int startCount() {
      return startCount;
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
      startCount++;
      startedPort = localPort;
      if (factory.consumeFailure()) {
        throw new IllegalStateException("forced start failure");
      }
      factory.consumeHook().run();
      health = EndpointHealth.HEALTHY;
      Optional<Long> expiresAt = lifetime.map(duration -> clock.getAsLong() + duration.toMillis());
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

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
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
