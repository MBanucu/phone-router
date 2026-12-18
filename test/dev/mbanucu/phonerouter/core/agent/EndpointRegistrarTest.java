package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.StaleGenerationException;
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

/** JVM tests for registering an endpoint message and resolving it back. */
public final class EndpointRegistrarTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;
  private static final String TOKEN = "gadget-secret";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-register-test");
    try {
      parsesRegisterMessageJson();
      rejectsRegisterMessageWithBlankService();
      registerFlipsEndpointAndResolveReturnsIt(directory.resolve("resolve.db"));
      registerRejectsStaleLeaseGeneration(directory.resolve("stale.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS EndpointRegistrarTest");
  }

  private static void parsesRegisterMessageJson() {
    String json =
        "{\"service\":\"herdr\",\"provider\":\"cloudflare-quick\","
            + "\"endpoint\":\"https://herdr.example\",\"expiresAt\":1700000300000,"
            + "\"candidates\":[{\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\","
            + "\"ttl\":60,\"expiresAt\":1700000300000}]}";

    RegisterEndpointMessage message = RegisterEndpointMessage.fromJson(json);

    assertEquals("herdr", message.service());
    assertEquals(TunnelProvider.CLOUDFLARE_QUICK, message.provider());
    assertEquals("https://herdr.example", message.endpoint());
    assertEquals(EXPIRES_AT, message.expiresAt());
    assertEquals(1, message.candidates().size());
    assertEquals("https://tunnel.example", message.candidates().get(0).address());
    assertEquals(json, message.toJson());
  }

  private static void rejectsRegisterMessageWithBlankService() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                RegisterEndpointMessage.fromJson(
                    "{\"service\":\"\",\"provider\":\"cloudflare-quick\","
                        + "\"endpoint\":\"https://herdr.example\","
                        + "\"expiresAt\":1700000300000,\"candidates\":[]}"));

    assertContains("service", error.getMessage());
  }

  private static void registerFlipsEndpointAndResolveReturnsIt(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);

    Endpoint stored =
        fixture.registrar.register(registerMessage("https://herdr.example"), agent(1L));

    assertEquals(1L, stored.generation());
    assertEquals("laptop-agent", stored.gadget());
    assertEquals("unknown", stored.health().wireValue());
    Response response =
        fixture.handler.handle(
            new Request(
                "GET",
                "/_resolve/herdr",
                Map.of("Authorization", "Bearer " + TOKEN),
                new byte[0]));

    assertEquals(200, response.status());
    assertEquals(
        "{\"service\":\"herdr\",\"provider\":\"cloudflare-quick\","
            + "\"endpoint\":\"https://herdr.example\",\"generation\":1,"
            + "\"issuedAt\":1700000000000,\"expiresAt\":1700000300000,\"health\":\"unknown\","
            + "\"candidates\":["
            + "{\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\",\"ttl\":60,"
            + "\"expiresAt\":1700000300000},"
            + "{\"kind\":\"loopback\",\"address\":\"127.0.0.1:7681\",\"ttl\":60,"
            + "\"expiresAt\":1700000300000}]}",
        bodyText(response));
  }

  private static void registerRejectsStaleLeaseGeneration(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.registrar.register(registerMessage("https://one.example"), agent(1L));
    fixture.registrar.register(registerMessage("https://two.example"), agent(2L));

    assertThrows(
        StaleGenerationException.class,
        () -> fixture.registrar.register(registerMessage("https://stale.example"), agent(1L)));
  }

  private static final class Fixture {
    final RouterHandler handler;
    final EndpointRegistrar registrar;

    Fixture(RouterHandler handler, EndpointRegistrar registrar) {
      this.handler = handler;
      this.registrar = registrar;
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
        new EndpointRegistrar(endpoints, () -> NOW));
  }

  private static RegisterEndpointMessage registerMessage(String endpoint) {
    return new RegisterEndpointMessage(
        "herdr",
        TunnelProvider.CLOUDFLARE_QUICK,
        endpoint,
        EXPIRES_AT,
        List.of(
            new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT),
            new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, EXPIRES_AT)));
  }

  private static AdmittedAgent agent(long generation) {
    return new AdmittedAgent(
        "laptop-agent",
        TunnelOwner.SUPERVISED,
        new TunnelLease("lease-" + generation, generation, EXPIRES_AT - 10_000L));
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
