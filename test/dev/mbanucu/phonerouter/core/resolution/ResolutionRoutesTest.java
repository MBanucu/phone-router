package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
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

/** JVM tests for the GET /_resolve/<service> lookup endpoint. */
public final class ResolutionRoutesTest {
  private static final String JSON_TYPE = "application/json; charset=utf-8";
  private static final String TOKEN = "gadget-secret";
  private static final String AUTHORIZED_JSON =
      "{\"service\":\"herdr\",\"provider\":\"cloudflare-quick\","
          + "\"endpoint\":\"https://one.example\",\"generation\":1,"
          + "\"issuedAt\":4000000000000,\"expiresAt\":4000000300000,\"health\":\"healthy\","
          + "\"fallback\":\"https://fallback.example\","
          + "\"candidates\":["
          + "{\"kind\":\"loopback\",\"address\":\"127.0.0.1:7681\",\"ttl\":60,"
          + "\"expiresAt\":4000000300000},"
          + "{\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\",\"ttl\":60,"
          + "\"expiresAt\":4000000300000}]}";
  private static final String UNAUTHORIZED_JSON =
      "{\"service\":\"herdr\",\"provider\":\"cloudflare-quick\","
          + "\"endpoint\":\"https://one.example\",\"generation\":1,"
          + "\"issuedAt\":4000000000000,\"expiresAt\":4000000300000,\"health\":\"healthy\","
          + "\"fallback\":\"https://fallback.example\","
          + "\"candidates\":["
          + "{\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\",\"ttl\":60,"
          + "\"expiresAt\":4000000300000}]}";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-resolution-test");
    try {
      authorizedResolveReturnsEndpointWithCandidates(directory);
      unauthorizedResolveOmitsLocalCandidates(directory);
      wrongTokenOmitsLocalCandidates(directory);
      resolveUnknownServiceReturnsNotFound(directory);
      resolveWithoutServiceReturnsNotFound(directory);
      resolveRejectsUnsupportedMethod(directory);
      resolveIgnoresQueryString(directory);
      expiredLeaseResolveReturnsNotFound(directory);
      expiredLifetimeResolveReturnsNotFound(directory);
      expiredCandidateIsOmitted(directory);
      localOnlyResolveHidesPublicEndpointAndTunnelCandidates(directory);
      neverResolveHidesLocalCandidatesFromAuthorizedCallers(directory);
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS ResolutionRoutesTest");
  }

  private static void authorizedResolveReturnsEndpointWithCandidates(Path directory)
      throws Exception {
    Fixture fixture = fixture(directory.resolve("authorized.db"));
    fixture.endpoints.flip(endpoint());

    Response response =
        send(fixture.handler, "GET", "/_resolve/herdr", Map.of("Authorization", "Bearer " + TOKEN));

    assertEquals(200, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    assertEquals(AUTHORIZED_JSON, bodyText(response));
  }

  private static void unauthorizedResolveOmitsLocalCandidates(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("unauthorized.db"));
    fixture.endpoints.flip(endpoint());

    Response response = send(fixture.handler, "GET", "/_resolve/herdr", Collections.emptyMap());

    assertEquals(200, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    assertEquals(UNAUTHORIZED_JSON, bodyText(response));
  }

  private static void wrongTokenOmitsLocalCandidates(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("wrong-token.db"));
    fixture.endpoints.flip(endpoint());

    Response response =
        send(fixture.handler, "GET", "/_resolve/herdr", Map.of("Authorization", "Bearer wrong"));

    assertEquals(200, response.status());
    assertEquals(UNAUTHORIZED_JSON, bodyText(response));
  }

  private static void resolveUnknownServiceReturnsNotFound(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("missing.db"));

    Response response =
        send(
            fixture.handler,
            "GET",
            "/_resolve/missing",
            Map.of("Authorization", "Bearer " + TOKEN));

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static void resolveWithoutServiceReturnsNotFound(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("no-service.db"));

    Response response = send(fixture.handler, "GET", "/_resolve/", Collections.emptyMap());

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static void resolveRejectsUnsupportedMethod(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("method.db"));

    Response response = send(fixture.handler, "POST", "/_resolve/herdr", Collections.emptyMap());

    assertEquals(405, response.status());
    assertEquals("GET", response.headers().get("Allow"));
  }

  private static void resolveIgnoresQueryString(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("query.db"));
    fixture.endpoints.flip(endpoint());

    Response response =
        send(
            fixture.handler,
            "GET",
            "/_resolve/herdr?refresh=1",
            Map.of("Authorization", "Bearer " + TOKEN));

    assertEquals(200, response.status());
    assertEquals(AUTHORIZED_JSON, bodyText(response));
  }

  private static void expiredLeaseResolveReturnsNotFound(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("expired-lease.db"));
    long now = System.currentTimeMillis();
    fixture.endpoints.flip(endpoint(now - 120_000L, now - 60_000L, now + 3_600_000L));

    Response response =
        send(fixture.handler, "GET", "/_resolve/herdr", Map.of("Authorization", "Bearer " + TOKEN));

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static void expiredLifetimeResolveReturnsNotFound(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("expired-lifetime.db"));
    long now = System.currentTimeMillis();
    fixture.endpoints.flip(endpoint(now - 120_000L, now + 3_600_000L, now - 60_000L));

    Response response =
        send(fixture.handler, "GET", "/_resolve/herdr", Map.of("Authorization", "Bearer " + TOKEN));

    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
  }

  private static void expiredCandidateIsOmitted(Path directory) throws Exception {
    Fixture fixture = fixture(directory.resolve("expired-candidate.db"));
    long now = System.currentTimeMillis();
    Endpoint base = endpoint(now - 1_000L, now + 600_000L, now + 3_600_000L);
    Endpoint withExpiredCandidate =
        new Endpoint(
            base.service(),
            base.gadget(),
            base.provider(),
            base.tunnelOwner(),
            base.endpoint(),
            base.generation(),
            base.issuedAt(),
            base.expiresAt(),
            base.health(),
            base.leaseExpiresAt(),
            base.fallback(),
            List.of(
                new Candidate(CandidateKind.TUNNEL, "https://fresh.example", 60, now + 60_000L),
                new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, now - 1_000L)));
    fixture.endpoints.flip(withExpiredCandidate);

    Response response =
        send(fixture.handler, "GET", "/_resolve/herdr", Map.of("Authorization", "Bearer " + TOKEN));

    assertEquals(200, response.status());
    String body = bodyText(response);
    assertEquals(true, body.contains("https://fresh.example"));
    assertEquals(false, body.contains("127.0.0.1:7681"));
  }

  private static void localOnlyResolveHidesPublicEndpointAndTunnelCandidates(Path directory)
      throws Exception {
    Fixture fixture = fixture(directory.resolve("local-only.db"));
    new SqliteRouteDao(fixture.database).create(route(ShortcutMode.LOCAL_ONLY));
    fixture.endpoints.flip(endpoint());

    Response authorized =
        send(fixture.handler, "GET", "/_resolve/herdr", Map.of("Authorization", "Bearer " + TOKEN));
    String body = bodyText(authorized);
    assertEquals(200, authorized.status());
    assertEquals(true, body.contains("127.0.0.1:7681"));
    assertEquals(false, body.contains("https://one.example"));
    assertEquals(false, body.contains("https://fallback.example"));
    assertEquals(false, body.contains("https://tunnel.example"));

    Response unauthorized = send(fixture.handler, "GET", "/_resolve/herdr", Collections.emptyMap());
    assertEquals(404, unauthorized.status());
  }

  private static void neverResolveHidesLocalCandidatesFromAuthorizedCallers(Path directory)
      throws Exception {
    Fixture fixture = fixture(directory.resolve("never.db"));
    new SqliteRouteDao(fixture.database).create(route(ShortcutMode.NEVER));
    fixture.endpoints.flip(endpoint());

    Response authorized =
        send(fixture.handler, "GET", "/_resolve/herdr", Map.of("Authorization", "Bearer " + TOKEN));
    String body = bodyText(authorized);
    assertEquals(200, authorized.status());
    assertEquals(true, body.contains("https://one.example"));
    assertEquals(true, body.contains("https://tunnel.example"));
    assertEquals(false, body.contains("127.0.0.1:7681"));
  }

  private static Route route(ShortcutMode shortcutMode) {
    return new Route(
        "herdr",
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/herdr",
        "http://127.0.0.1:7681",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.CLOUDFLARE_QUICK,
        ResolutionMode.DIRECTORY,
        TunnelOwner.SUPERVISED,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        shortcutMode,
        "");
  }

  private static final class Fixture {
    final RouterHandler handler;
    final SqliteEndpointDao endpoints;
    final SqliteCliDatabase database;

    Fixture(RouterHandler handler, SqliteEndpointDao endpoints, SqliteCliDatabase database) {
      this.handler = handler;
      this.endpoints = endpoints;
      this.database = database;
    }
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    return new Fixture(new RouterHandler(database, TOKEN::equals), endpoints, database);
  }

  private static Response send(
      RouterHandler handler, String method, String target, Map<String, String> headers)
      throws Exception {
    return handler.handle(new Request(method, target, headers, new byte[0]));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static Endpoint endpoint() {
    return endpoint(4_000_000_000_000L, 4_000_000_100_000L, 4_000_000_300_000L);
  }

  private static Endpoint endpoint(long issuedAt, long leaseExpiresAt, long expiresAt) {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://one.example",
        1,
        issuedAt,
        expiresAt,
        EndpointHealth.HEALTHY,
        leaseExpiresAt,
        Optional.of("https://fallback.example"),
        List.of(
            new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, expiresAt),
            new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, expiresAt)));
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
}
