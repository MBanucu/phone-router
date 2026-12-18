package dev.mbanucu.phonerouter;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.alert.AlertChannel;
import dev.mbanucu.phonerouter.core.alert.AlertChannelCapabilities;
import dev.mbanucu.phonerouter.core.alert.AlertChannelKind;
import dev.mbanucu.phonerouter.core.alert.AlertChannelRegistry;
import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.alert.AlertSeverity;
import dev.mbanucu.phonerouter.core.alert.AlertStrategy;
import dev.mbanucu.phonerouter.core.alert.AlertType;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.controlplane.BuiltInControlPlaneTransports;
import dev.mbanucu.phonerouter.core.events.BuiltInEventTransports;
import dev.mbanucu.phonerouter.core.handover.HandoverReason;
import dev.mbanucu.phonerouter.core.handover.HandoverRequest;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Wiring test: RouterHandler and RouterService install and emit alerts through built-ins. */
public final class AlertWiringTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-alert-wiring-test");
    try {
      routerServiceWiresAndroidNotificationAlertChannel();
      routerHandlerExposesBuiltInAlertRegistry(directory.resolve("registry.db"));
      failureEmitsAlertWithoutPrivateAddressOrSecret(directory.resolve("failure.db"));
      rotationAndLeakHandoversEmitAlerts(directory.resolve("handovers.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AlertWiringTest");
  }

  private static void routerServiceWiresAndroidNotificationAlertChannel() throws IOException {
    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));
    assertContains(service, "BuiltInAlertChannels.registry(alertNotifier)");
    assertContains(service, "AndroidAlertNotifier");
    assertContains(service, "new RouterHandler(");
    assertContains(service, "alertChannels");
    assertContains(service, "routerHandler.alerts().close()");

    String adapter =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/AndroidAlertNotifier.java"));
    assertContains(adapter, "implements AlertNotificationSink");
    assertContains(adapter, "NotificationManager");
    assertContains(adapter, "AndroidNotificationAlertChannel.CHANNEL_ID");
    assertContains(adapter, "AndroidNotificationAlertChannel.NOTIFICATION_ID");
  }

  private static void routerHandlerExposesBuiltInAlertRegistry(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    RouterHandler router =
        new RouterHandler(
            database,
            token -> false,
            new TunnelProviderRegistry(),
            new SessionStore(),
            BuiltInEventTransports.registry(),
            BuiltInControlPlaneTransports.registry());
    assertEquals(
        List.of(
            AlertChannelKind.ANDROID_NOTIFICATION,
            AlertChannelKind.EMAIL,
            AlertChannelKind.LOG_ONLY,
            AlertChannelKind.NTFY,
            AlertChannelKind.WEBHOOK),
        router.alertChannels().channels().stream().map(AlertChannel::kind).toList());
    assertContains(router.alertChannels().capabilityTable(), "| android-notification | no |");
    assertEquals(AlertStrategy.defaults(), router.alertStrategy());
    router.alerts().close();
  }

  private static void failureEmitsAlertWithoutPrivateAddressOrSecret(Path databaseFile)
      throws Exception {
    Recorder recorder = new Recorder();
    Fixture fixture = fixture(databaseFile, recorder);
    fixture.registry.register(new FailingPlugin());

    assertThrows(
        RuntimeException.class,
        () ->
            fixture
                .router
                .tunnels()
                .start(
                    new ManagedService(
                        "herdr",
                        7681,
                        new ProviderStrategy(
                            List.of(TunnelProvider.CLOUDFLARE_QUICK),
                            new ProviderConstraints(
                                TunnelProtocol.HTTP, Optional.empty(), false)))));

    if (!recorder.latch.await(2, TimeUnit.SECONDS)) {
      throw new AssertionError("failure alert was not delivered");
    }
    AlertEvent event = recorder.events.get(0);
    assertEquals(AlertType.FAILURE, event.type());
    assertEquals(AlertSeverity.WARNING, event.severity());
    assertEquals("herdr", event.service());
    assertEquals("tunnel-start", event.reason());
    String payload = event.toJson();
    JsonObject parsed = JsonObject.parse(payload);
    assertEquals("failure", parsed.requireString("type"));
    assertNotContains(payload, "10.0.0.5");
    assertNotContains(payload, "http://");
    assertNotContains(payload, "top-secret");
    fixture.router.alerts().close();
  }

  private static void rotationAndLeakHandoversEmitAlerts(Path databaseFile) throws Exception {
    Recorder recorder = new Recorder();
    Fixture fixture = fixture(databaseFile, recorder);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    endpoints.flip(endpoint("leak-svc", 1, "https://leak.example"));
    endpoints.flip(endpoint("rot-svc", 1, "https://rot.example"));

    fixture
        .router
        .handovers()
        .start(
            new HandoverRequest(
                "leak-svc",
                endpoint("leak-svc", 2, "https://leak-new.example"),
                HandoverReason.LEAK,
                HandoverMode.ACK_BARRIER,
                NOW + 10_000L,
                0L),
            NOW);
    fixture
        .router
        .handovers()
        .start(
            new HandoverRequest(
                "rot-svc",
                endpoint("rot-svc", 2, "https://rot-new.example"),
                HandoverReason.ROTATION,
                HandoverMode.ACK_BARRIER,
                NOW + 10_000L,
                0L),
            NOW);

    long deadline = System.currentTimeMillis() + 2_000L;
    while (recorder.events.size() < 2 && System.currentTimeMillis() < deadline) {
      Thread.sleep(10L);
    }
    assertEquals(2, recorder.events.size());
    AlertEvent leak = find(recorder.events, "leak-svc");
    AlertEvent rotation = find(recorder.events, "rot-svc");
    assertEquals(AlertType.LEAK, leak.type());
    assertEquals(AlertSeverity.CRITICAL, leak.severity());
    assertEquals("handover-leak", leak.reason());
    assertEquals(AlertType.ROTATION, rotation.type());
    assertEquals(AlertSeverity.INFO, rotation.severity());
    assertEquals("handover-rotation", rotation.reason());
    assertNotContains(leak.toJson(), "https://leak-new.example");
    assertNotContains(rotation.toJson(), "https://rot-new.example");
    fixture.router.alerts().close();
  }

  private static AlertEvent find(List<AlertEvent> events, String service) {
    for (AlertEvent event : events) {
      if (event.service().equals(service)) {
        return event;
      }
    }
    throw new AssertionError("missing alert for service " + service);
  }

  private static Fixture fixture(Path databaseFile, Recorder recorder) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    AlertChannelRegistry alertChannels = new AlertChannelRegistry();
    alertChannels.register(recorder);
    AlertStrategy strategy =
        new AlertStrategy(routeMap(AlertChannelKind.LOG_ONLY), 0L, 60_000L, 100);
    TunnelProviderRegistry tunnelRegistry = new TunnelProviderRegistry();
    RouterHandler router =
        new RouterHandler(
            database,
            token -> false,
            tunnelRegistry,
            new SessionStore(),
            BuiltInEventTransports.registry(),
            BuiltInControlPlaneTransports.registry(),
            alertChannels,
            strategy);
    return new Fixture(database, tunnelRegistry, router);
  }

  private static Map<AlertSeverity, List<AlertChannelKind>> routeMap(AlertChannelKind kind) {
    Map<AlertSeverity, List<AlertChannelKind>> routes = new EnumMap<>(AlertSeverity.class);
    for (AlertSeverity severity : AlertSeverity.values()) {
      routes.put(severity, List.of(kind));
    }
    return routes;
  }

  private static Endpoint endpoint(String service, long generation, String address) {
    return new Endpoint(
        service,
        "phone",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        generation,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        EXPIRES_AT,
        Optional.empty(),
        List.of());
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final TunnelProviderRegistry registry;
    final RouterHandler router;

    Fixture(SqliteCliDatabase database, TunnelProviderRegistry registry, RouterHandler router) {
      this.database = database;
      this.registry = registry;
      this.router = router;
    }
  }

  private static final class Recorder implements AlertChannel {
    final List<AlertEvent> events = new CopyOnWriteArrayList<>();
    final CountDownLatch latch = new CountDownLatch(1);

    @Override
    public AlertChannelKind kind() {
      return AlertChannelKind.LOG_ONLY;
    }

    @Override
    public AlertChannelCapabilities capabilities() {
      return new AlertChannelCapabilities(true, "test alert recorder");
    }

    @Override
    public void deliver(AlertEvent event) {
      events.add(event);
      latch.countDown();
    }
  }

  private static final class FailingPlugin implements TunnelProviderPlugin {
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
          RunnerRequirement.embedded(),
          "failing test provider");
    }

    @Override
    public TunnelEndpoint start(int localPort) {
      throw new IllegalStateException("connect http://10.0.0.5:7681 failed token=top-secret");
    }

    @Override
    public EndpointHealth health() {
      return EndpointHealth.UNHEALTHY;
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

  @FunctionalInterface
  private interface ThrowingAction {
    void run() throws Exception;
  }

  private static void assertThrows(Class<? extends RuntimeException> type, ThrowingAction action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    } catch (Exception error) {
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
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

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
