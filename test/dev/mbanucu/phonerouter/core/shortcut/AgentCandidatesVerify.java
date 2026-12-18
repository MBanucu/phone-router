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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Scenario for scripts/verify-agent-candidates.sh: fake agent registration shows local options. */
public final class AgentCandidatesVerify {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;
  private static final String TOKEN = "verify-agent-candidates-token";

  public static void main(String[] args) throws Exception {
    Path databaseFile = Files.createTempFile("phone-router-agent-candidates-verify", ".db");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
      EndpointRegistrar registrar = new EndpointRegistrar(endpoints, () -> NOW);
      Endpoint registered =
          registrar.register(
              new RegisterEndpointMessage(
                  "herdr",
                  TunnelProvider.CLOUDFLARE_QUICK,
                  "https://herdr.example",
                  EXPIRES_AT,
                  List.of(
                      new Candidate(
                          CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT))),
              new AdmittedAgent(
                  "fake-laptop-agent",
                  TunnelOwner.SUPERVISED,
                  new TunnelLease("lease-1", 1L, EXPIRES_AT)));
      System.out.println(
          "fake agent registered herdr endpoint="
              + registered.endpoint()
              + " generation="
              + registered.generation());

      AgentCandidatePublisher publisher = new AgentCandidatePublisher(endpoints, () -> NOW);
      publisher.register(
          "herdr",
          List.of(
              new Candidate(CandidateKind.LAN, "192.168.1.20:7681", 60, NOW + 60_000L),
              new Candidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 20, NOW + 20_000L)));
      System.out.println(
          "agent candidates published: lan=192.168.1.20:7681 overlay=100.64.0.7:7681");

      RouterHandler handler = new RouterHandler(database, TOKEN::equals);
      Response response =
          handler.handle(
              new Request(
                  "GET",
                  "/_resolve/herdr",
                  Map.of("Authorization", "Bearer " + TOKEN),
                  new byte[0]));
      String body = new String(response.body(), StandardCharsets.UTF_8);
      System.out.println("resolve authorized: " + body);
      requireContains(body, "\"kind\":\"lan\",\"address\":\"192.168.1.20:7681\"");
      requireContains(body, "\"kind\":\"overlay\",\"address\":\"100.64.0.7:7681\"");
      requireContains(body, "\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\"");

      Response anonymous =
          handler.handle(
              new Request("GET", "/_resolve/herdr", Collections.emptyMap(), new byte[0]));
      String anonymousBody = new String(anonymous.body(), StandardCharsets.UTF_8);
      System.out.println("resolve unauthorized: " + anonymousBody);
      requireAbsent(anonymousBody, "\"kind\":\"lan\"");
      requireAbsent(anonymousBody, "\"kind\":\"overlay\"");
      System.out.println("PASS verify-agent-candidates");
    } finally {
      Files.deleteIfExists(databaseFile);
    }
  }

  private static void requireContains(String actual, String expectedPart) {
    if (!actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void requireAbsent(String actual, String unexpectedPart) {
    if (actual.contains(unexpectedPart)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + unexpectedPart + ">");
    }
  }
}
