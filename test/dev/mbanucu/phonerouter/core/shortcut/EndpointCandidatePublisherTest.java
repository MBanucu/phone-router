package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.events.EndpointEvent;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** JVM tests for publishing TTL shortcut candidates into endpoint records and events. */
public final class EndpointCandidatePublisherTest {
  private static final long NOW = 4_000_000_000_000L;
  private static final long ENDPOINT_EXPIRES_AT = NOW + 3_600_000L;
  private static final String TOKEN = "verify-candidates-token";
  private static final Candidate TUNNEL =
      new Candidate(CandidateKind.TUNNEL, "https://herdr.example", 3600, ENDPOINT_EXPIRES_AT);
  private static final Candidate HOTSPOT =
      new Candidate(CandidateKind.HOTSPOT, "192.168.43.10:7681", 30, NOW + 30_000L);
  private static final Candidate AGENT_LAN =
      new Candidate(CandidateKind.LAN, "192.168.1.50:7681", 300, ENDPOINT_EXPIRES_AT);

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-endpoint-candidates-test");
    try {
      syncPublishesHotspotCandidateWithTtlAndEvent(directory.resolve("publish.db"));
      syncWithoutHotspotWithdrawsCandidateAndPublishesEvent(directory.resolve("toggle.db"));
      syncPreservesOtherSourceLocalCandidates(directory.resolve("preserve.db"));
      withdrawRemovesPublishedCandidatesAndPublishesEvent(directory.resolve("withdraw.db"));
      sweepWithdrawsExpiredCandidatesAndPublishesEvent(directory.resolve("sweep.db"));
      unchangedSyncDoesNotWriteOrPublishEvent(directory.resolve("unchanged.db"));
      syncWithoutEndpointReturnsEmpty(directory.resolve("no-endpoint.db"));
      updateCandidatesIsFencedByGeneration(directory.resolve("fence.db"));
      liveSubscriberReceivesCandidatesChangedEvent(directory.resolve("live.db"));
      resolveShowsHotspotBeforeToggleAndHidesAfter(directory.resolve("resolve.db"));
      validateRejectsBadInput(directory.resolve("validation.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS EndpointCandidatePublisherTest");
  }

  private static void syncPublishesHotspotCandidateWithTtlAndEvent(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    fixture.events.clear();
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));

    Optional<Endpoint> updated = fixture.publisher.sync("herdr", 7681, NOW);

    List<Candidate> expectedCandidates = List.of(HOTSPOT, TUNNEL);
    Endpoint expected = endpoint("herdr", expectedCandidates);
    assertEquals(Optional.of(expected), updated);
    assertEquals(Optional.of(expected), fixture.endpoints.findByService("herdr"));
    assertEquals(1L, updated.get().generation());
    assertEquals(1, fixture.events.size());
    EndpointEvent event = fixture.events.get(0);
    assertEquals("candidates.changed", event.type());
    assertEquals(expected, event.endpoint());
    JsonObject eventJson = JsonObject.parse(event.toJson());
    assertEquals("candidates.changed", eventJson.requireString("type"));
    assertEquals(
        List.of("hotspot", "tunnel"),
        eventJson.requireObjectList("candidates").stream()
            .map(candidate -> candidate.requireString("kind"))
            .toList());
  }

  private static void syncWithoutHotspotWithdrawsCandidateAndPublishesEvent(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));
    fixture.publisher.sync("herdr", 7681, NOW);
    fixture.events.clear();

    fixture.addresses.clear();
    Optional<Endpoint> updated = fixture.publisher.sync("herdr", 7681, NOW + 1_000L);

    Endpoint expected = endpoint("herdr", List.of(TUNNEL));
    assertEquals(Optional.of(expected), updated);
    assertEquals(1, fixture.events.size());
    assertEquals("candidates.changed", fixture.events.get(0).type());
    assertEquals(expected, fixture.events.get(0).endpoint());
  }

  private static void syncPreservesOtherSourceLocalCandidates(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(AGENT_LAN, TUNNEL)));
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));

    Optional<Endpoint> published = fixture.publisher.sync("herdr", 7681, NOW);

    assertEquals(Optional.of(endpoint("herdr", List.of(HOTSPOT, AGENT_LAN, TUNNEL))), published);
    fixture.addresses.clear();
    Optional<Endpoint> withdrawn = fixture.publisher.withdraw("herdr", NOW + 1_000L);
    assertEquals(Optional.of(endpoint("herdr", List.of(AGENT_LAN, TUNNEL))), withdrawn);
  }

  private static void withdrawRemovesPublishedCandidatesAndPublishesEvent(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));
    fixture.publisher.sync("herdr", 7681, NOW);
    fixture.events.clear();

    Optional<Endpoint> updated = fixture.publisher.withdraw("herdr", NOW + 1_000L);

    Endpoint expected = endpoint("herdr", List.of(TUNNEL));
    assertEquals(Optional.of(expected), updated);
    assertEquals(1, fixture.events.size());
    assertEquals("candidates.changed", fixture.events.get(0).type());
    assertEquals(expected, fixture.events.get(0).endpoint());
  }

  private static void sweepWithdrawsExpiredCandidatesAndPublishesEvent(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));
    fixture.publisher.sync("herdr", 7681, NOW);
    fixture.events.clear();

    List<Endpoint> changed = fixture.publisher.sweep(NOW + 30_000L);

    Endpoint expected = endpoint("herdr", List.of(TUNNEL));
    assertEquals(List.of(expected), changed);
    assertEquals(Optional.of(expected), fixture.endpoints.findByService("herdr"));
    assertEquals(1, fixture.events.size());
    assertEquals("candidates.changed", fixture.events.get(0).type());

    assertEquals(List.of(), fixture.publisher.sweep(NOW + 30_000L));
    assertEquals(1, fixture.events.size());
  }

  private static void unchangedSyncDoesNotWriteOrPublishEvent(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    Endpoint stored = fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));
    Endpoint published = fixture.publisher.sync("herdr", 7681, NOW).orElseThrow();
    fixture.events.clear();

    Optional<Endpoint> updated = fixture.publisher.sync("herdr", 7681, NOW);

    assertEquals(Optional.of(published), updated);
    assertEquals(1L, stored.generation());
    assertEquals(List.of(), fixture.events);
  }

  private static void syncWithoutEndpointReturnsEmpty(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));

    assertEquals(Optional.empty(), fixture.publisher.sync("herdr", 7681, NOW));
    assertEquals(List.of(), fixture.events);
  }

  private static void updateCandidatesIsFencedByGeneration(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    Endpoint current = fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    fixture.events.clear();

    Optional<Endpoint> stale =
        fixture.endpoints.updateCandidates("herdr", current.generation() - 1, List.of());
    Optional<Endpoint> unchanged =
        fixture.endpoints.updateCandidates("herdr", current.generation(), current.candidates());
    Optional<Endpoint> missing =
        fixture.endpoints.updateCandidates("notes", current.generation(), List.of());

    assertEquals(Optional.empty(), stale);
    assertEquals(Optional.of(current), unchanged);
    assertEquals(Optional.empty(), missing);
    assertEquals(Optional.of(current), fixture.endpoints.findByService("herdr"));
    assertEquals(List.of(), fixture.events);
  }

  private static void liveSubscriberReceivesCandidatesChangedEvent(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    List<String> received = new ArrayList<>();
    fixture.hub.subscribe(Set.of("herdr"), received::add);
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));

    fixture.publisher.sync("herdr", 7681, NOW);

    assertEquals(1, received.size());
    JsonObject event = JsonObject.parse(received.get(0));
    assertEquals("candidates.changed", event.requireString("type"));
    assertEquals(
        List.of("hotspot", "tunnel"),
        event.requireObjectList("candidates").stream()
            .map(candidate -> candidate.requireString("kind"))
            .toList());
  }

  private static void resolveShowsHotspotBeforeToggleAndHidesAfter(Path databaseFile)
      throws Exception {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));

    assertEquals(
        List.of("tunnel"),
        resolveCandidateKinds(fixture.handler, Map.of("Authorization", "Bearer " + TOKEN)));
    fixture.addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));
    fixture.publisher.sync("herdr", 7681, NOW);
    JsonObject authorizedResolve =
        resolveResponse(fixture.handler, Map.of("Authorization", "Bearer " + TOKEN));
    assertEquals(List.of("hotspot", "tunnel"), candidateKinds(authorizedResolve));
    JsonObject hotspot = authorizedResolve.requireObjectList("candidates").get(0);
    assertEquals("192.168.43.10:7681", hotspot.requireString("address"));
    assertEquals(30L, hotspot.requireLong("ttl"));
    assertEquals(NOW + 30_000L, hotspot.requireLong("expiresAt"));
    assertEquals(List.of("tunnel"), candidateKinds(resolveResponse(fixture.handler, Map.of())));

    fixture.addresses.clear();
    fixture.publisher.sync("herdr", 7681, NOW + 1_000L);
    assertEquals(
        List.of("tunnel"),
        candidateKinds(
            resolveResponse(fixture.handler, Map.of("Authorization", "Bearer " + TOKEN))));
  }

  private static void validateRejectsBadInput(Path databaseFile) {
    Fixture fixture = new Fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", List.of(TUNNEL)));

    assertThrows(
        IllegalArgumentException.class, () -> fixture.publisher.sync("bad/service", 7681, NOW));
    assertThrows(IllegalArgumentException.class, () -> fixture.publisher.sync("herdr", 0, NOW));
    assertThrows(IllegalArgumentException.class, () -> fixture.publisher.sync("herdr", 7681, -1));
    assertThrows(IllegalArgumentException.class, () -> fixture.publisher.withdraw("", NOW));
    assertThrows(IllegalArgumentException.class, () -> fixture.publisher.withdraw("herdr", -1));
    assertThrows(IllegalArgumentException.class, () -> fixture.publisher.sweep(-1));
    assertThrows(
        IllegalArgumentException.class, () -> fixture.endpoints.updateCandidates("", 1, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> fixture.endpoints.updateCandidates("herdr", 0, List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> fixture.endpoints.updateCandidates("herdr", 1, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new EndpointCandidatePublisher(null, fixture.candidates));
    assertThrows(
        IllegalArgumentException.class,
        () -> new EndpointCandidatePublisher(fixture.endpoints, null));
  }

  private static List<String> resolveCandidateKinds(
      RouterHandler handler, Map<String, String> headers) throws Exception {
    return candidateKinds(resolveResponse(handler, headers));
  }

  private static JsonObject resolveResponse(RouterHandler handler, Map<String, String> headers)
      throws Exception {
    Response response = handler.handle(new Request("GET", "/_resolve/herdr", headers, new byte[0]));
    assertEquals(200, response.status());
    return JsonObject.parse(new String(response.body(), StandardCharsets.UTF_8));
  }

  private static List<String> candidateKinds(JsonObject resolveJson) {
    return resolveJson.requireObjectList("candidates").stream()
        .map(candidate -> candidate.requireString("kind"))
        .toList();
  }

  private static final class Fixture {
    final EventHub hub = new EventHub();
    final List<EndpointEvent> events = new ArrayList<>();
    final List<NetworkAddress> addresses = new ArrayList<>();
    final SqliteEndpointDao endpoints;
    final CandidatePublisher candidates;
    final EndpointCandidatePublisher publisher;
    final RouterHandler handler;

    Fixture(Path databaseFile) {
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      endpoints =
          new SqliteEndpointDao(
              database,
              event -> {
                events.add(event);
                hub.publish(event);
              });
      CandidateSourceRegistry sources = new CandidateSourceRegistry();
      sources.register(new InterfaceCandidateSource(() -> List.copyOf(addresses), 30));
      candidates = new CandidatePublisher(sources);
      publisher = new EndpointCandidatePublisher(endpoints, candidates);
      handler =
          new RouterHandler(
              database,
              new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime),
              TOKEN::equals,
              hub);
    }
  }

  private static Endpoint endpoint(String service, List<Candidate> candidates) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        NOW,
        ENDPOINT_EXPIRES_AT,
        EndpointHealth.HEALTHY,
        ENDPOINT_EXPIRES_AT,
        Optional.empty(),
        candidates);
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

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
