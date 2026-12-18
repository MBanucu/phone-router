package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** JVM tests for the bounded endpoint event replay log and the subscribe `since` cursor. */
public final class EventReplayLogTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-event-replay-test");
    try {
      flipRecordsEndpointChangedEvent(directory.resolve("flip-record.db"));
      replaySkipsEventsAtOrBeforeSince(directory.resolve("skip-old.db"));
      replayReturnsOnlySubscribedServices(directory.resolve("subscribed.db"));
      replayReturnsEventsInSequenceOrder(directory.resolve("order.db"));
      logKeepsOnlyLatestEvents(directory.resolve("bounded-count.db"));
      logPrunesEventsOlderThanRetention(directory.resolve("bounded-time.db"));
      replayFallsBackToSnapshotBeyondEventWindow(directory.resolve("fallback-count.db"));
      replayFallsBackToSnapshotBeyondRetentionWindow(directory.resolve("fallback-time.db"));
      replayMarksOnlyExpiredServicesForSnapshot(directory.resolve("fallback-mixed.db"));
      subscribeMessageParsesSince();
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS EventReplayLogTest");
  }

  private static void flipRecordsEndpointChangedEvent(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint("herdr", "https://herdr.example", 1));
    SqliteEventLog eventLog = new SqliteEventLog(database);

    ReplayResult replay = eventLog.replay(List.of("herdr"), Map.of("herdr", 0L));
    List<EndpointEvent> replayed = replay.events();

    assertEquals(1, replayed.size());
    assertTrue(replay.resyncServices().isEmpty(), "fresh replay must not request resync");
    EndpointEvent event = replayed.get(0);
    assertEquals(1L, event.seq());
    assertEquals("endpoint.changed", event.type());
    assertEquals("herdr", event.service());
    assertEquals(1L, event.generation());
    JsonObject json = JsonObject.parse(event.toJson());
    assertEquals("endpoint.changed", json.requireString("type"));
    assertEquals("herdr", json.requireString("service"));
    assertEquals(1L, json.requireLong("generation"));
    assertEquals("https://herdr.example", json.requireString("endpoint"));
    assertEquals("cloudflare-quick", json.requireString("provider"));
    assertEquals(1L, json.requireLong("seq"));
    String body = event.toJson();
    assertTrue(!body.contains("gadget"), "event leaked gadget: " + body);
    assertTrue(!body.contains("tunnelOwner"), "event leaked tunnelOwner: " + body);
    assertTrue(!body.contains("leaseExpiresAt"), "event leaked leaseExpiresAt: " + body);
  }

  private static void replaySkipsEventsAtOrBeforeSince(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint("herdr", "https://one.example", 1));
    endpoints.flip(endpoint("herdr", "https://two.example", 1));
    SqliteEventLog eventLog = new SqliteEventLog(database);

    List<EndpointEvent> missed = eventLog.replay(List.of("herdr"), Map.of("herdr", 1L)).events();
    List<EndpointEvent> current = eventLog.replay(List.of("herdr"), Map.of("herdr", 2L)).events();

    assertEquals(1, missed.size());
    assertEquals(2L, missed.get(0).generation());
    assertEquals("https://two.example", missed.get(0).endpoint().endpoint());
    assertEquals(0, current.size());
  }

  private static void replayReturnsOnlySubscribedServices(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint("herdr", "https://herdr.example", 1));
    endpoints.flip(endpoint("notes", "https://notes.example", 1));
    SqliteEventLog eventLog = new SqliteEventLog(database);

    List<EndpointEvent> herdrOnly =
        eventLog.replay(List.of("herdr"), Map.of("herdr", 0L, "notes", 0L)).events();
    List<EndpointEvent> withoutSince =
        eventLog.replay(List.of("herdr"), Map.of("notes", 0L)).events();

    assertEquals(1, herdrOnly.size());
    assertEquals("herdr", herdrOnly.get(0).service());
    assertEquals(0, withoutSince.size());
  }

  private static void replayReturnsEventsInSequenceOrder(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint("herdr", "https://one.example", 1));
    endpoints.flip(endpoint("notes", "https://notes.example", 1));
    endpoints.flip(endpoint("herdr", "https://two.example", 1));
    SqliteEventLog eventLog = new SqliteEventLog(database);

    List<EndpointEvent> replayed =
        eventLog.replay(List.of("notes", "herdr"), Map.of("herdr", 0L, "notes", 0L)).events();

    assertEquals(3, replayed.size());
    assertEquals(1L, replayed.get(0).seq());
    assertEquals(2L, replayed.get(1).seq());
    assertEquals(3L, replayed.get(2).seq());
    assertEquals("herdr", replayed.get(0).service());
    assertEquals("notes", replayed.get(1).service());
    assertEquals("herdr", replayed.get(2).service());
  }

  private static void logKeepsOnlyLatestEvents(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEventLog eventLog = new SqliteEventLog(database, 3, 86_400_000L);
    long now = 1_700_000_000_000L;
    for (int generation = 1; generation <= 4; generation++) {
      eventLog.recordEndpointChanged(
          endpoint("herdr", "https://endpoint-" + generation + ".example", generation),
          now + generation);
    }

    List<EndpointEvent> replayed = eventLog.replay(List.of("herdr"), Map.of("herdr", 1L)).events();

    assertEquals(3, replayed.size());
    assertEquals(2L, replayed.get(0).generation());
    assertEquals(3L, replayed.get(1).generation());
    assertEquals(4L, replayed.get(2).generation());
  }

  private static void logPrunesEventsOlderThanRetention(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEventLog eventLog = new SqliteEventLog(database, 100, 1000L);
    eventLog.recordEndpointChanged(endpoint("herdr", "https://old.example", 1), 10_000L);
    eventLog.recordEndpointChanged(endpoint("herdr", "https://new.example", 2), 20_000L);

    List<EndpointEvent> replayed = eventLog.replay(List.of("herdr"), Map.of("herdr", 1L)).events();

    assertEquals(1, replayed.size());
    assertEquals(2L, replayed.get(0).generation());
    assertEquals("https://new.example", replayed.get(0).endpoint().endpoint());
  }

  private static void replayFallsBackToSnapshotBeyondEventWindow(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEventLog eventLog = new SqliteEventLog(database, 2, 86_400_000L);
    long now = 1_700_000_000_000L;
    for (int generation = 1; generation <= 3; generation++) {
      eventLog.recordEndpointChanged(
          endpoint("herdr", "https://endpoint-" + generation + ".example", generation),
          now + generation);
    }

    ReplayResult stale = eventLog.replay(List.of("herdr"), Map.of("herdr", 0L));
    ReplayResult current = eventLog.replay(List.of("herdr"), Map.of("herdr", 1L));

    assertEquals(0, stale.events().size());
    assertEquals(Set.of("herdr"), stale.resyncServices());
    assertEquals(2, current.events().size());
    assertEquals(2L, current.events().get(0).generation());
    assertEquals(3L, current.events().get(1).generation());
    assertTrue(current.resyncServices().isEmpty(), "in-window cursor must not resync");
  }

  private static void replayFallsBackToSnapshotBeyondRetentionWindow(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEventLog eventLog = new SqliteEventLog(database, 100, 1000L);
    eventLog.recordEndpointChanged(endpoint("herdr", "https://old.example", 1), 10_000L);
    eventLog.recordEndpointChanged(endpoint("herdr", "https://new.example", 2), 20_000L);

    ReplayResult stale = eventLog.replay(List.of("herdr"), Map.of("herdr", 0L));
    ReplayResult current = eventLog.replay(List.of("herdr"), Map.of("herdr", 1L));

    assertEquals(0, stale.events().size());
    assertEquals(Set.of("herdr"), stale.resyncServices());
    assertEquals(1, current.events().size());
    assertEquals(2L, current.events().get(0).generation());
    assertTrue(current.resyncServices().isEmpty(), "cursor at the window floor must replay");
  }

  private static void replayMarksOnlyExpiredServicesForSnapshot(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteEventLog eventLog = new SqliteEventLog(database, 2, 86_400_000L);
    long now = 1_700_000_000_000L;
    eventLog.recordEndpointChanged(endpoint("herdr", "https://one.example", 1), now);
    eventLog.recordEndpointChanged(endpoint("notes", "https://notes.example", 1), now + 1);
    eventLog.recordEndpointChanged(endpoint("herdr", "https://two.example", 2), now + 2);

    ReplayResult result =
        eventLog.replay(List.of("herdr", "notes"), Map.of("herdr", 0L, "notes", 0L));

    assertEquals(Set.of("herdr"), result.resyncServices());
    assertEquals(1, result.events().size());
    assertEquals("notes", result.events().get(0).service());
    assertEquals(1L, result.events().get(0).generation());
  }

  private static void subscribeMessageParsesSince() {
    SubscribeMessage message =
        SubscribeMessage.fromJson("{\"services\":[\"herdr\"],\"since\":{\"herdr\":1,\"notes\":0}}");
    SubscribeMessage withoutSince = SubscribeMessage.fromJson("{\"services\":[\"herdr\"]}");

    assertEquals(List.of("herdr"), message.services());
    assertEquals(Map.of("herdr", 1L, "notes", 0L), message.since());
    assertEquals(Map.of(), withoutSince.since());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SubscribeMessage.fromJson("{\"services\":[\"herdr\"],\"since\":{\"herdr\":\"one\"}}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> SubscribeMessage.fromJson("{\"services\":[\"herdr\"],\"since\":{\"herdr\":-1}}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> SubscribeMessage.fromJson("{\"services\":[\"herdr\"],\"since\":[]}"));
  }

  private static SqliteCliDatabase openDatabase(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return database;
  }

  private static Endpoint endpoint(String service, String address, long generation) {
    return new Endpoint(
        service,
        "herdr-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        generation,
        1_700_000_000_000L,
        1_700_000_300_000L,
        EndpointHealth.HEALTHY,
        1_700_000_100_000L,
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
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertThrows(Class<? extends Throwable> expected, Runnable action) {
    try {
      action.run();
    } catch (Throwable error) {
      if (expected.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + expected.getSimpleName() + " but got " + error, error);
    }
    throw new AssertionError("expected " + expected.getSimpleName() + " but nothing was thrown");
  }
}
