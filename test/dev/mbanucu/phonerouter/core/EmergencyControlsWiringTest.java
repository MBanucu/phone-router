package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.alert.AlertChannel;
import dev.mbanucu.phonerouter.core.alert.AlertChannelCapabilities;
import dev.mbanucu.phonerouter.core.alert.AlertChannelKind;
import dev.mbanucu.phonerouter.core.alert.AlertChannelRegistry;
import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.alert.AlertSeverity;
import dev.mbanucu.phonerouter.core.alert.AlertStrategy;
import dev.mbanucu.phonerouter.core.alert.AlertType;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.controlplane.BuiltInControlPlaneTransports;
import dev.mbanucu.phonerouter.core.events.BuiltInEventTransports;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** Wiring test: RouterHandler emergency controls reach agents, audit, alerts and listeners. */
public final class EmergencyControlsWiringTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-emergency-wiring-test");
    try {
      rotateAllSignalsAgentAuditsAndAlerts(directory.resolve("rotate.db"));
      killSwitchSignalsStopsPersistsAuditsAlertsAndReenables(directory.resolve("kill.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS EmergencyControlsWiringTest");
  }

  private static void rotateAllSignalsAgentAuditsAndAlerts(Path databaseFile) throws Exception {
    Fixture fixture = new Fixture(databaseFile);
    List<String> sent = new ArrayList<>();
    fixture.router.agents().commands().connect("laptop-agent", sent::add);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    endpoints.flip(endpoint("mail", "laptop-agent"));

    LeakRotation.Result result = fixture.router.rotateAllOnLeak(NOW);

    assertEquals(List.of("mail"), result.rotatedAgents());
    assertEquals(1, sent.size());
    JsonObject frame = JsonObject.parse(sent.get(0));
    assertEquals("rotate-now", frame.requireString("command"));
    assertEquals("mail", frame.requireString("service"));
    assertAudit(fixture.database, AuditAction.ROTATE_ALL, "mail", "leak-suspected");
    awaitAlert(fixture.alerts, AlertType.LEAK, "leak-rotate-all");
    fixture.router.alerts().close();
  }

  private static void killSwitchSignalsStopsPersistsAuditsAlertsAndReenables(Path databaseFile)
      throws Exception {
    Fixture fixture = new Fixture(databaseFile);
    List<String> sent = new ArrayList<>();
    fixture.router.agents().commands().connect("laptop-agent", sent::add);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    endpoints.flip(endpoint("mail", "laptop-agent"));
    MemoryKillStore store = new MemoryKillStore();
    AtomicBoolean listenersStopped = new AtomicBoolean();

    KillSwitch kill = fixture.router.killSwitch(store, () -> listenersStopped.set(true));
    KillSwitch.Outcome outcome = kill.engage();

    assertEquals(false, outcome.alreadyEngaged());
    assertEquals(List.of("mail"), outcome.teardownServices());
    assertEquals(true, store.engaged);
    assertEquals(true, listenersStopped.get());
    assertEquals(Optional.empty(), endpoints.findByService("mail"));
    assertEquals(1, sent.size());
    JsonObject frame = JsonObject.parse(sent.get(0));
    assertEquals("teardown", frame.requireString("command"));
    assertEquals("mail", frame.requireString("service"));
    assertAudit(fixture.database, AuditAction.KILL_SWITCH, "mail", "kill-switch");
    awaitAlert(fixture.alerts, AlertType.LEAK, "kill-switch-engaged");

    boolean reenabled = kill.reenable();

    assertEquals(true, reenabled);
    assertEquals(false, store.engaged);
    assertAudit(fixture.database, AuditAction.REENABLE, "directory", "user-reenabled");
    awaitAlert(fixture.alerts, AlertType.ROTATION, "kill-switch-reenabled");
    fixture.router.alerts().close();
  }

  private static void assertAudit(
      SqliteCliDatabase database, AuditAction action, String service, String reason) {
    List<AuditEntry> entries = new SqliteAuditDao(database).findAll();
    for (AuditEntry entry : entries) {
      if (entry.action() == action
          && entry.service().equals(service)
          && entry.reason().equals(reason)) {
        return;
      }
    }
    throw new AssertionError("missing audit " + action.wireValue() + " for " + service);
  }

  private static void awaitAlert(List<AlertEvent> alerts, AlertType type, String reason)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 2_000L;
    while (System.currentTimeMillis() < deadline) {
      for (AlertEvent event : alerts) {
        if (event.type() == type && event.reason().equals(reason)) {
          return;
        }
      }
      Thread.sleep(10L);
    }
    throw new AssertionError("missing alert " + reason);
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final List<AlertEvent> alerts = new CopyOnWriteArrayList<>();
    final RouterHandler router;

    Fixture(Path databaseFile) {
      database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      AlertChannelRegistry channels = new AlertChannelRegistry();
      channels.register(
          new AlertChannel() {
            @Override
            public AlertChannelKind kind() {
              return AlertChannelKind.LOG_ONLY;
            }

            @Override
            public AlertChannelCapabilities capabilities() {
              return new AlertChannelCapabilities(true, "test recorder");
            }

            @Override
            public void deliver(AlertEvent event) {
              alerts.add(event);
            }
          });
      router =
          new RouterHandler(
              database,
              token -> false,
              new TunnelProviderRegistry(),
              new SessionStore(),
              BuiltInEventTransports.registry(),
              BuiltInControlPlaneTransports.registry(),
              channels,
              strategy());
    }

    private static AlertStrategy strategy() {
      Map<AlertSeverity, List<AlertChannelKind>> routes = new EnumMap<>(AlertSeverity.class);
      for (AlertSeverity severity : AlertSeverity.values()) {
        routes.put(severity, List.of(AlertChannelKind.LOG_ONLY));
      }
      return new AlertStrategy(routes, 0L, 60_000L, 100);
    }
  }

  private static final class MemoryKillStore implements KillSwitch.Store {
    boolean engaged;

    @Override
    public boolean isEngaged() {
      return engaged;
    }

    @Override
    public void persistEngaged(boolean engaged) {
      this.engaged = engaged;
    }
  }

  private static Endpoint endpoint(String service, String gadget) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://" + service + ".example",
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        EXPIRES_AT,
        Optional.empty(),
        List.of());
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
