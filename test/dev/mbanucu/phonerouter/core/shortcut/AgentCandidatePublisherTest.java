package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.agent.AdmittedAgent;
import dev.mbanucu.phonerouter.core.agent.EndpointRegistrar;
import dev.mbanucu.phonerouter.core.agent.RegisterEndpointMessage;
import dev.mbanucu.phonerouter.core.agent.TunnelLease;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for publishing agent-registered LAN/overlay candidates into resolution. */
public final class AgentCandidatePublisherTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;
  private static final String TOKEN = "gadget-secret";
  private static final Candidate TUNNEL =
      new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT);
  private static final Candidate LAN =
      new Candidate(CandidateKind.LAN, "192.168.1.20:7681", 60, NOW + 60_000L);
  private static final Candidate OVERLAY =
      new Candidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 20, NOW + 20_000L);

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-agent-candidates-test");
    try {
      storesAgentLanAndOverlayCandidatesAndResolveReturnsThem(directory.resolve("resolve.db"));
      unauthorizedResolveHidesAgentLocalCandidates(directory.resolve("unauthorized.db"));
      replacesOnlyPreviousAgentCandidates(directory.resolve("replace.db"));
      withdrawRemovesAgentCandidatesFromEndpoint(directory.resolve("withdraw.db"));
      validatesInputAndMissingEndpoint(directory.resolve("validate.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AgentCandidatePublisherTest");
  }

  private static void storesAgentLanAndOverlayCandidatesAndResolveReturnsThem(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    fakeAgentRegistration(fixture, List.of(TUNNEL));
    AgentCandidatePublisher publisher = fixture.publisher();

    Endpoint stored = publisher.register("herdr", List.of(LAN, OVERLAY));

    assertEquals(List.of(LAN, OVERLAY, TUNNEL), stored.candidates());
    Response response = resolve(fixture.handler, Map.of("Authorization", "Bearer " + TOKEN));
    assertEquals(200, response.status());
    assertEquals(
        "{\"service\":\"herdr\",\"provider\":\"cloudflare-quick\","
            + "\"endpoint\":\"https://herdr.example\",\"generation\":1,"
            + "\"issuedAt\":1700000000000,\"expiresAt\":1700000300000,\"health\":\"unknown\","
            + "\"candidates\":["
            + "{\"kind\":\"lan\",\"address\":\"192.168.1.20:7681\",\"ttl\":60,"
            + "\"expiresAt\":1700000060000},"
            + "{\"kind\":\"overlay\",\"address\":\"100.64.0.7:7681\",\"ttl\":20,"
            + "\"expiresAt\":1700000020000},"
            + "{\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\",\"ttl\":60,"
            + "\"expiresAt\":1700000300000}]}",
        bodyText(response));
  }

  private static void unauthorizedResolveHidesAgentLocalCandidates(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    fakeAgentRegistration(fixture, List.of(TUNNEL));
    fixture.publisher().register("herdr", List.of(LAN, OVERLAY));

    Response response = resolve(fixture.handler, Collections.emptyMap());

    assertEquals(
        "{\"service\":\"herdr\",\"provider\":\"cloudflare-quick\","
            + "\"endpoint\":\"https://herdr.example\",\"generation\":1,"
            + "\"issuedAt\":1700000000000,\"expiresAt\":1700000300000,\"health\":\"unknown\","
            + "\"candidates\":["
            + "{\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\",\"ttl\":60,"
            + "\"expiresAt\":1700000300000}]}",
        bodyText(response));
  }

  private static void replacesOnlyPreviousAgentCandidates(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    Candidate hotspot =
        new Candidate(CandidateKind.HOTSPOT, "192.168.43.10:7681", 60, NOW + 60_000L);
    fakeAgentRegistration(fixture, List.of(hotspot, TUNNEL));
    AgentCandidatePublisher publisher = fixture.publisher();
    publisher.register("herdr", List.of(LAN));

    Endpoint replaced = publisher.register("herdr", List.of(OVERLAY));

    assertEquals(List.of(hotspot, OVERLAY, TUNNEL), replaced.candidates());
  }

  private static void withdrawRemovesAgentCandidatesFromEndpoint(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    fakeAgentRegistration(fixture, List.of(TUNNEL));
    AgentCandidatePublisher publisher = fixture.publisher();
    publisher.register("herdr", List.of(LAN, OVERLAY));

    Optional<Endpoint> withdrawn = publisher.withdraw("herdr");

    assertEquals(true, withdrawn.isPresent());
    assertEquals(List.of(TUNNEL), withdrawn.get().candidates());
    assertEquals(Optional.empty(), publisher.withdraw("herdr"));
  }

  private static void validatesInputAndMissingEndpoint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    AgentCandidatePublisher publisher = fixture.publisher();

    IllegalArgumentException missing =
        assertThrows(
            IllegalArgumentException.class, () -> publisher.register("missing", List.of(LAN)));
    assertContains("no endpoint", missing.getMessage());
    IllegalArgumentException nonLocal =
        assertThrows(
            IllegalArgumentException.class,
            () -> {
              fakeAgentRegistration(fixture, List.of(TUNNEL));
              publisher.register(
                  "herdr",
                  List.of(
                      new Candidate(
                          CandidateKind.TUNNEL, "https://other.example", 60, NOW + 60_000L)));
            });
    assertContains("local", nonLocal.getMessage());
    assertThrows(IllegalArgumentException.class, () -> publisher.register(" ", List.of(LAN)));
    assertThrows(IllegalArgumentException.class, () -> publisher.register("herdr", List.of()));
    assertThrows(IllegalArgumentException.class, () -> publisher.withdraw(" "));
    assertThrows(IllegalArgumentException.class, () -> new AgentCandidatePublisher(null));
  }

  private static final class Fixture {
    final RouterHandler handler;
    final SqliteEndpointDao endpoints;
    final EndpointRegistrar registrar;
    final SqliteCliDatabase database;

    Fixture(
        RouterHandler handler,
        SqliteEndpointDao endpoints,
        EndpointRegistrar registrar,
        SqliteCliDatabase database) {
      this.handler = handler;
      this.endpoints = endpoints;
      this.registrar = registrar;
      this.database = database;
    }

    AgentCandidatePublisher publisher() {
      return new AgentCandidatePublisher(endpoints, () -> NOW);
    }
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    return new Fixture(
        new RouterHandler(database, TOKEN::equals),
        endpoints,
        new EndpointRegistrar(endpoints, () -> NOW),
        database);
  }

  private static void fakeAgentRegistration(Fixture fixture, List<Candidate> candidates) {
    fixture.registrar.register(
        new RegisterEndpointMessage(
            "herdr",
            TunnelProvider.CLOUDFLARE_QUICK,
            "https://herdr.example",
            EXPIRES_AT,
            candidates),
        new AdmittedAgent(
            "laptop-agent", TunnelOwner.SUPERVISED, new TunnelLease("lease-1", 1L, EXPIRES_AT)));
  }

  private static Response resolve(RouterHandler handler, Map<String, String> headers)
      throws Exception {
    return handler.handle(new Request("GET", "/_resolve/herdr", headers, new byte[0]));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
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
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
