package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for wiring the handover state machine to registry flips, retirement, and events. */
public final class HandoverCoordinatorTest {
  private static final long STARTED_AT = 1_700_000_000_000L;
  private static final long DEADLINE = STARTED_AT + 60_000L;
  private static final long DRAIN_GRACE = 5_000L;

  public static void main(String[] args) throws Exception {
    startFlipsRegistryAndAnnouncesHandover();
    retiresAfterAllSubscribersAcknowledgeAndDrainGrace();
    deadlineRetiresWithMissingAcker();
    barrierSkippedRetiresImmediately();
    retirementListenerReceivesRetirement();
    overlapTimerRetiresAtDeadline();
    pullOnlySubscriberDoesNotBlock();
    unknownOrMismatchedAckIsIgnored();
    ackAndSweepRaceRetiresExactlyOnce();
    System.out.println("PASS HandoverCoordinatorTest");
  }

  private static void startFlipsRegistryAndAnnouncesHandover() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<String> events = new CopyOnWriteArrayList<>();
      fixture.hub.subscribe(Set.of("herdr"), events::add);

      HandoverStarted started =
          fixture.coordinator.start(request("https://herdr-new.example"), STARTED_AT);

      assertEquals("handover-1", started.handoverId());
      assertEquals(2L, started.endpoint().generation());
      assertEquals("https://herdr-new.example", started.endpoint().endpoint());
      assertEquals(Optional.of("https://herdr.example"), started.endpoint().fallback());
      assertEquals(HandoverState.AWAITING_ACKS, started.state());
      assertEquals(Optional.of(started.endpoint()), fixture.endpoints.findByService("herdr"));

      assertEquals(1, events.size());
      String json = events.get(0);
      JsonObject event = JsonObject.parse(json);
      assertEquals("endpoint.changed", event.requireString("type"));
      assertEquals("herdr", event.requireString("service"));
      assertEquals(2L, event.requireLong("generation"));
      assertEquals("https://herdr-new.example", event.requireString("endpoint"));
      assertEquals("https://herdr.example", event.requireString("fallback"));
      assertEquals("rotation", event.requireString("reason"));
      assertEquals("handover-1", event.requireString("handoverId"));
      assertEquals(DEADLINE, event.requireLong("ackDeadline"));
      assertEquals(true, field(json, "ackRequired"));
      assertEquals(2L, event.requireLong("seq"));
    }
  }

  private static void retiresAfterAllSubscribersAcknowledgeAndDrainGrace() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<String> firstEvents = new CopyOnWriteArrayList<>();
      List<String> secondEvents = new CopyOnWriteArrayList<>();
      EventHub.Subscription first = fixture.hub.subscribe(Set.of("herdr"), firstEvents::add);
      EventHub.Subscription second = fixture.hub.subscribe(Set.of("herdr"), secondEvents::add);

      HandoverStarted started =
          fixture.coordinator.start(request("https://herdr-new.example"), STARTED_AT);
      String handoverId = started.handoverId();

      assertEquals(
          Optional.of(AckOutcome.RECORDED),
          fixture.coordinator.acknowledge(
              first.id(), new EndpointAck(handoverId, "herdr", 2), STARTED_AT + 1_000L));
      assertEquals(
          Optional.of("https://herdr.example"),
          fixture.endpoints.findByService("herdr").orElseThrow().fallback());
      assertTrue(
          fixture.coordinator.sweep(STARTED_AT + 2_000L).isEmpty(),
          "handover must wait for the second subscriber");

      assertEquals(
          Optional.of(AckOutcome.RECORDED),
          fixture.coordinator.acknowledge(
              second.id(), new EndpointAck(handoverId, "herdr", 0), STARTED_AT + 3_000L));
      assertTrue(
          fixture.coordinator.sweep(STARTED_AT + 7_999L).isEmpty(),
          "drain grace must finish before retirement");
      assertTrue(
          fixture.endpoints.findByService("herdr").orElseThrow().fallback().isPresent(),
          "fallback stays until retirement");

      List<HandoverRetirement> retirements = fixture.coordinator.sweep(STARTED_AT + 8_000L);

      assertEquals(1, retirements.size());
      HandoverRetirement retirement = retirements.get(0);
      assertEquals(handoverId, retirement.handoverId());
      assertEquals(STARTED_AT + 8_000L, retirement.retiredAt());
      assertEquals(List.of(), retirement.missingSubscribers());
      assertEquals(2, retirement.activeSessionsOnOld());
      assertTrue(
          fixture.endpoints.findByService("herdr").orElseThrow().fallback().isEmpty(),
          "retirement clears the old endpoint fallback");
      assertEquals(2L, fixture.endpoints.findByService("herdr").orElseThrow().generation());
      assertEquals(List.of(), fixture.coordinator.sweep(STARTED_AT + 9_000L));
      assertEquals(
          Optional.empty(),
          fixture.coordinator.acknowledge(
              first.id(), new EndpointAck(handoverId, "herdr", 0), STARTED_AT + 9_000L));

      for (List<String> events : List.of(firstEvents, secondEvents)) {
        assertEquals(2, events.size());
        assertEquals("endpoint.changed", JsonObject.parse(events.get(0)).requireString("type"));
        String json = events.get(1);
        JsonObject retired = JsonObject.parse(json);
        assertEquals("endpoint.retired", retired.requireString("type"));
        assertEquals("herdr", retired.requireString("service"));
        assertEquals(1L, retired.requireLong("generation"));
        assertEquals("https://herdr.example", retired.requireString("endpoint"));
        assertEquals("rotation", retired.requireString("reason"));
        assertEquals(handoverId, retired.requireString("handoverId"));
        assertEquals(false, field(json, "ackRequired"));
        assertEquals(3L, retired.requireLong("seq"));
        assertTrue(
            field(json, "missingSubscribers") == null,
            "all-ack retirement omits missingSubscribers");
      }
    }
  }

  private static void deadlineRetiresWithMissingAcker() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<String> firstEvents = new CopyOnWriteArrayList<>();
      List<String> secondEvents = new CopyOnWriteArrayList<>();
      EventHub.Subscription first = fixture.hub.subscribe(Set.of("herdr"), firstEvents::add);
      EventHub.Subscription second = fixture.hub.subscribe(Set.of("herdr"), secondEvents::add);

      HandoverStarted started =
          fixture.coordinator.start(request("https://herdr-new.example"), STARTED_AT);
      fixture.coordinator.acknowledge(
          first.id(), new EndpointAck(started.handoverId(), "herdr", 1), STARTED_AT + 1_000L);

      assertTrue(
          fixture.coordinator.sweep(DEADLINE - 1L).isEmpty(), "deadline has not arrived yet");
      List<HandoverRetirement> retirements = fixture.coordinator.sweep(DEADLINE);

      assertEquals(1, retirements.size());
      assertEquals(List.of(second.id()), retirements.get(0).missingSubscribers());
      assertTrue(
          fixture.endpoints.findByService("herdr").orElseThrow().fallback().isEmpty(),
          "deadline retirement clears the fallback");
      String retiredJson = secondEvents.get(1);
      assertEquals(List.of(second.id()), listField(retiredJson, "missingSubscribers"));
    }
  }

  private static void barrierSkippedRetiresImmediately() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<String> events = new CopyOnWriteArrayList<>();
      fixture.hub.subscribe(Set.of("herdr"), events::add);

      HandoverStarted started =
          fixture.coordinator.start(
              request("https://herdr-new.example", HandoverReason.LEAK), STARTED_AT);

      assertEquals(HandoverState.RETIRED, started.state());
      assertTrue(
          fixture.endpoints.findByService("herdr").orElseThrow().fallback().isEmpty(),
          "leak retirement clears the fallback immediately");
      assertEquals(2, events.size());
      assertEquals("endpoint.changed", JsonObject.parse(events.get(0)).requireString("type"));
      assertEquals(false, field(events.get(0), "ackRequired"));
      assertEquals("endpoint.retired", JsonObject.parse(events.get(1)).requireString("type"));
    }
  }

  private static void retirementListenerReceivesRetirement() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<HandoverRetirement> retired = new ArrayList<>();
      fixture.coordinator.addRetirementListener(retired::add);

      HandoverStarted started =
          fixture.coordinator.start(
              request("https://herdr-new.example", HandoverReason.LEAK), STARTED_AT);

      assertEquals(1, retired.size());
      assertEquals(started.handoverId(), retired.get(0).handoverId());
      assertEquals(HandoverReason.LEAK, retired.get(0).reason());
    }
  }

  private static void overlapTimerRetiresAtDeadline() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<String> events = new CopyOnWriteArrayList<>();
      EventHub.Subscription subscription = fixture.hub.subscribe(Set.of("herdr"), events::add);

      HandoverStarted started =
          fixture.coordinator.start(
              request(
                  "https://herdr-new.example", HandoverReason.ROTATION, HandoverMode.OVERLAP_TIMER),
              STARTED_AT);

      assertEquals(HandoverState.DRAINING, started.state());
      assertEquals(
          Optional.of(AckOutcome.RECORDED),
          fixture.coordinator.acknowledge(
              subscription.id(),
              new EndpointAck(started.handoverId(), "herdr", 1),
              STARTED_AT + 1_000L));
      assertTrue(fixture.coordinator.sweep(DEADLINE - 1L).isEmpty(), "overlap still running");

      List<HandoverRetirement> retirements = fixture.coordinator.sweep(DEADLINE);

      assertEquals(1, retirements.size());
      assertEquals(DEADLINE, retirements.get(0).retiredAt());
      assertEquals(1, retirements.get(0).activeSessionsOnOld());
    }
  }

  private static void pullOnlySubscriberDoesNotBlock() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<String> pullEvents = new CopyOnWriteArrayList<>();
      List<String> ackEvents = new CopyOnWriteArrayList<>();
      EventHub.Subscription pullOnly =
          fixture.hub.subscribe(Set.of("herdr"), SubscriberKind.PULL_ONLY, pullEvents::add);
      EventHub.Subscription ackCapable = fixture.hub.subscribe(Set.of("herdr"), ackEvents::add);

      HandoverStarted started =
          fixture.coordinator.start(request("https://herdr-new.example"), STARTED_AT);
      assertEquals(
          Optional.of(AckOutcome.NOT_REQUIRED),
          fixture.coordinator.acknowledge(
              pullOnly.id(),
              new EndpointAck(started.handoverId(), "herdr", 5),
              STARTED_AT + 1_000L));
      assertEquals(
          Optional.of(AckOutcome.RECORDED),
          fixture.coordinator.acknowledge(
              ackCapable.id(),
              new EndpointAck(started.handoverId(), "herdr", 1),
              STARTED_AT + 2_000L));

      List<HandoverRetirement> retirements =
          fixture.coordinator.sweep(STARTED_AT + 2_000L + DRAIN_GRACE);

      assertEquals(1, retirements.size());
      assertEquals(List.of(), retirements.get(0).missingSubscribers());
      assertEquals(1, retirements.get(0).activeSessionsOnOld());
    }
  }

  private static void unknownOrMismatchedAckIsIgnored() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<String> events = new CopyOnWriteArrayList<>();
      EventHub.Subscription subscription = fixture.hub.subscribe(Set.of("herdr"), events::add);

      assertEquals(
          Optional.empty(),
          fixture.coordinator.acknowledge(
              subscription.id(), new EndpointAck("missing", "herdr", 0), STARTED_AT));
      HandoverStarted started =
          fixture.coordinator.start(request("https://herdr-new.example"), STARTED_AT);
      assertEquals(
          Optional.empty(),
          fixture.coordinator.acknowledge(
              subscription.id(),
              new EndpointAck(started.handoverId(), "notes", 0),
              STARTED_AT + 1_000L));
      assertEquals(
          Optional.of(AckOutcome.RECORDED),
          fixture.coordinator.acknowledge(
              subscription.id(),
              new EndpointAck(started.handoverId(), "herdr", 0),
              STARTED_AT + 2_000L));
    }
  }

  private static void ackAndSweepRaceRetiresExactlyOnce() throws Exception {
    try (Fixture fixture = new Fixture()) {
      List<String> events = new CopyOnWriteArrayList<>();
      EventHub.Subscription subscription = fixture.hub.subscribe(Set.of("herdr"), events::add);
      AtomicInteger retirements = new AtomicInteger();
      fixture.coordinator.addRetirementListener(retirement -> retirements.incrementAndGet());
      int rounds = 10;
      long sweepAt = STARTED_AT + DRAIN_GRACE;
      AtomicInteger unexpected = new AtomicInteger();
      for (int round = 0; round < rounds; round++) {
        HandoverRequest request =
            new HandoverRequest(
                "herdr",
                endpoint("herdr", "https://herdr-race-" + round + ".example"),
                HandoverReason.ROTATION,
                HandoverMode.ACK_BARRIER,
                sweepAt,
                DRAIN_GRACE);
        HandoverStarted started = fixture.coordinator.start(request, STARTED_AT);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        Thread ackThread =
            new Thread(() -> {
              try {
                start.await();
                fixture.coordinator.acknowledge(
                    subscription.id(), new EndpointAck(started.handoverId(), "herdr", 1), sweepAt);
              } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                unexpected.incrementAndGet();
              } catch (RuntimeException error) {
                unexpected.incrementAndGet();
              } finally {
                done.countDown();
              }
            });
        Thread sweepThread =
            new Thread(() -> {
              try {
                start.await();
                fixture.coordinator.sweep(sweepAt);
              } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                unexpected.incrementAndGet();
              } catch (RuntimeException error) {
                unexpected.incrementAndGet();
              } finally {
                done.countDown();
              }
            });
        ackThread.start();
        sweepThread.start();
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS), "handover race threads did not finish");
        ackThread.join();
        sweepThread.join();
      }

      assertEquals(0, unexpected.get());
      assertEquals(rounds, retirements.get());
      long retiredEvents =
          events.stream()
              .filter(
                  json -> "endpoint.retired".equals(JsonObject.parse(json).requireString("type")))
              .count();
      assertEquals((long) rounds, retiredEvents);
      assertTrue(
          fixture.endpoints.findByService("herdr").orElseThrow().fallback().isEmpty(),
          "retirement must clear the old endpoint fallback exactly once");
    }
  }

  private static HandoverRequest request(String replacement) {
    return request(replacement, HandoverReason.ROTATION);
  }

  private static HandoverRequest request(String replacement, HandoverReason reason) {
    return request(replacement, reason, HandoverMode.ACK_BARRIER);
  }

  private static HandoverRequest request(
      String replacement, HandoverReason reason, HandoverMode mode) {
    return new HandoverRequest(
        "herdr", endpoint("herdr", replacement), reason, mode, DEADLINE, DRAIN_GRACE);
  }

  private static Endpoint endpoint(String service, String address) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        STARTED_AT,
        STARTED_AT + 300_000L,
        EndpointHealth.HEALTHY,
        STARTED_AT + 100_000L,
        Optional.empty(),
        List.of());
  }

  @SuppressWarnings("unchecked")
  private static Object field(String json, String name) {
    return ((Map<String, Object>) Json.parse(json)).get(name);
  }

  private static List<String> listField(String json, String name) {
    Object value = field(json, name);
    if (!(value instanceof List)) {
      throw new AssertionError("expected array field " + name + " in " + json);
    }
    List<String> result = new ArrayList<>();
    for (Object item : (List<?>) value) {
      result.add(String.valueOf(item));
    }
    return result;
  }

  private static final class Fixture implements AutoCloseable {
    private final Path directory;
    private final EventHub hub = new EventHub();
    private final SqliteEndpointDao endpoints;
    private final SqliteEventLog eventLog;
    private final HandoverCoordinator coordinator;

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-handover-coordinator-test");
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("handover.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      endpoints = new SqliteEndpointDao(database, hub);
      eventLog = new SqliteEventLog(database);
      endpoints.flip(endpoint("herdr", "https://herdr.example"));
      AtomicInteger ids = new AtomicInteger();
      coordinator =
          new HandoverCoordinator(
              endpoints, eventLog, hub, () -> "handover-" + ids.incrementAndGet());
    }

    @Override
    public void close() throws IOException {
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(path);
        }
      }
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
