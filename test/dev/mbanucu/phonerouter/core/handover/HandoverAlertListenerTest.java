package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for handover start listeners: reasons reach alert wiring and failures are isolated. */
public final class HandoverAlertListenerTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-handover-alert-listener-test");
    try {
      startListenersReceiveReasonAndFailingListenerIsIsolated(directory.resolve("handover.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS HandoverAlertListenerTest");
  }

  private static void startListenersReceiveReasonAndFailingListenerIsIsolated(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint("herdr", 1));
    endpoints.flip(endpoint("mail", 1));
    EventHub hub = new EventHub();
    HandoverCoordinator coordinator =
        new HandoverCoordinator(endpoints, new SqliteEventLog(database), hub);
    List<String> alerts = new ArrayList<>();
    coordinator.addStartListener(start -> {
      throw new IllegalStateException("listener boom");
    });
    coordinator.addStartListener(start ->
        alerts.add(
            start.service() + ":" + start.reason().wireValue() + ":" + start.newGeneration()));

    coordinator.start(
        new HandoverRequest(
            "herdr",
            endpoint("herdr", 2),
            HandoverReason.LEAK,
            HandoverMode.ACK_BARRIER,
            NOW + 10_000L,
            0L),
        NOW);
    coordinator.start(
        new HandoverRequest(
            "mail",
            endpoint("mail", 2),
            HandoverReason.ROTATION,
            HandoverMode.ACK_BARRIER,
            NOW + 10_000L,
            0L),
        NOW);

    assertEquals(List.of("herdr:leak:2", "mail:rotation:2"), alerts);
    assertEquals(2L, endpoints.findByService("herdr").orElseThrow().generation());
    assertEquals(2L, endpoints.findByService("mail").orElseThrow().generation());
  }

  private static Endpoint endpoint(String service, long generation) {
    return new Endpoint(
        service,
        "phone",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://" + service + "-" + generation + ".example",
        generation,
        NOW,
        NOW + 300_000L,
        EndpointHealth.HEALTHY,
        NOW + 300_000L,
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
