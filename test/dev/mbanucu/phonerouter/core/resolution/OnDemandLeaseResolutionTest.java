package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.agent.OnDemandLease;
import dev.mbanucu.phonerouter.core.agent.OnDemandLeaseSource;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.EndpointAuthorizer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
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
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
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
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for on-demand resolution of published directory names. */
public final class OnDemandLeaseResolutionTest {
  private static final long NOW = 400_000_000_0000L;
  private static final long EXPIRES_AT = NOW + 60_000L;
  private static final String GADGET = "laptop-agent";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-ondemand-resolution-test");
    try {
      resolvesPublishedNameOnDemandWithoutStoringEndpoint(directory.resolve("happy.db"));
      failsClosedWhenSourceReturnsNoLease(directory.resolve("missing.db"));
      rejectsMismatchedExpiredAndLegacyPublishedNames(directory.resolve("invalid.db"));
      expiredPublishedNameNeverRequestsLease(directory.resolve("expired-name.db"));
      localOnlyShortcutModeDeniesOnDemandLease(directory.resolve("local-only.db"));
      unauthorizedCallerCannotSeeLocalLeaseAddress(directory.resolve("private.db"));
      storedEndpointWinsWithoutOnDemandRequest(directory.resolve("stored.db"));
      repeatedResolveAsksPublisherAgainWithoutPersistence(directory.resolve("repeat.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS OnDemandLeaseResolutionTest");
  }

  private static void resolvesPublishedNameOnDemandWithoutStoringEndpoint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile, (request, endpoint) -> true);
    fixture.publish("site.dir", 1, EXPIRES_AT);
    fixture.source.lease =
        Optional.of(
            new OnDemandLease(
                "site.dir",
                TunnelProvider.CLOUDFLARE_QUICK,
                "https://lease.example",
                4,
                EXPIRES_AT));

    Response response =
        send(
            fixture.handler,
            "GET",
            "/_resolve/site.dir",
            Map.of("Authorization", "Bearer gadget-token"));

    assertEquals(200, response.status());
    assertEquals("application/json; charset=utf-8", response.headers().get("Content-Type"));
    assertEquals(
        "{\"service\":\"site.dir\",\"provider\":\"cloudflare-quick\","
            + "\"endpoint\":\"https://lease.example\",\"generation\":4,"
            + "\"issuedAt\":4000000000000,\"expiresAt\":4000000060000,"
            + "\"health\":\"healthy\",\"candidates\":[]}",
        text(response));
    assertEquals(1, fixture.source.calls.size());
    SourceCall call = fixture.source.calls.get(0);
    assertEquals(GADGET, call.gadget());
    assertEquals("site.dir", call.service());
    assertEquals(ResolutionRoutes.ON_DEMAND_TIMEOUT_MILLIS, call.timeoutMillis());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("site.dir"));
    AuditEntry audit = fixture.audit.findLatest(AuditAction.RESOLVE, "site.dir").orElseThrow();
    assertEquals(4L, audit.generation());
  }

  private static void failsClosedWhenSourceReturnsNoLease(Path databaseFile) {
    Fixture fixture = fixture(databaseFile, (request, endpoint) -> true);
    fixture.publish("site.dir", 1, EXPIRES_AT);

    Response response = send(fixture.handler, "GET", "/_resolve/site.dir", Map.of());

    assertEquals(404, response.status());
    assertEquals("Not Found", text(response));
    assertEquals(1, fixture.source.calls.size());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("site.dir"));
  }

  private static void rejectsMismatchedExpiredAndLegacyPublishedNames(Path databaseFile) {
    Fixture fixture = fixture(databaseFile, (request, endpoint) -> true);
    fixture.publish("site.dir", 1, EXPIRES_AT);
    fixture.source.lease =
        Optional.of(
            new OnDemandLease(
                "other.dir",
                TunnelProvider.CLOUDFLARE_QUICK,
                "https://lease.example",
                1,
                EXPIRES_AT));
    assertEquals(404, send(fixture.handler, "GET", "/_resolve/site.dir", Map.of()).status());

    fixture.source.lease =
        Optional.of(
            new OnDemandLease(
                "site.dir", TunnelProvider.CLOUDFLARE_QUICK, "https://lease.example", 1, NOW - 1));
    assertEquals(404, send(fixture.handler, "GET", "/_resolve/site.dir", Map.of()).status());

    ResolutionRoutes legacy = legacyHandler(fixture);
    assertEquals(404, send(legacy, "GET", "/_resolve/site.dir", Map.of()).status());
  }

  private static void expiredPublishedNameNeverRequestsLease(Path databaseFile) {
    Fixture fixture = fixture(databaseFile, (request, endpoint) -> true);
    fixture.publish("site.dir", 1, EXPIRES_AT);
    fixture.clock.set(EXPIRES_AT);

    Response response = send(fixture.handler, "GET", "/_resolve/site.dir", Map.of());

    assertEquals(404, response.status());
    assertEquals(0, fixture.source.calls.size());
  }

  private static void localOnlyShortcutModeDeniesOnDemandLease(Path databaseFile) {
    Fixture fixture = fixture(databaseFile, (request, endpoint) -> true);
    fixture.publish("site.dir", 1, EXPIRES_AT);
    fixture.routes.create(
        new Route(
            "site.dir",
            Provider.NIXOS,
            Protocol.WEBSITE,
            "/site.dir",
            "http://127.0.0.1:8080",
            AuthMode.PUBLIC,
            RouteStatus.ACTIVE,
            TunnelProvider.CLOUDFLARE_QUICK,
            ResolutionMode.REDIRECT,
            TunnelOwner.SERVICE,
            UpdateMode.PUSH_PULL,
            HandoverMode.ACK_BARRIER,
            ShortcutMode.LOCAL_ONLY,
            "local only"));

    Response response =
        send(
            fixture.handler,
            "GET",
            "/_resolve/site.dir",
            Map.of("Authorization", "Bearer gadget-token"));

    assertEquals(404, response.status());
    assertEquals(0, fixture.source.calls.size());
  }

  private static void unauthorizedCallerCannotSeeLocalLeaseAddress(Path databaseFile) {
    Fixture fixture = fixture(databaseFile, (request, endpoint) -> false);
    fixture.publish("site.dir", 1, EXPIRES_AT);
    fixture.source.lease =
        Optional.of(
            new OnDemandLease(
                "site.dir",
                TunnelProvider.CLOUDFLARE_QUICK,
                "http://127.0.0.1:8080",
                1,
                EXPIRES_AT));

    Response response = send(fixture.handler, "GET", "/_resolve/site.dir", Map.of());

    assertEquals(404, response.status());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("site.dir"));
  }

  private static void storedEndpointWinsWithoutOnDemandRequest(Path databaseFile) {
    Fixture fixture = fixture(databaseFile, (request, endpoint) -> true);
    fixture.publish("site.dir", 1, EXPIRES_AT);
    fixture.endpoints.flip(
        new Endpoint(
            "site.dir",
            GADGET,
            TunnelProvider.PINGGY,
            TunnelOwner.SUPERVISED,
            "https://stored.example",
            1,
            NOW - 1_000L,
            EXPIRES_AT,
            EndpointHealth.HEALTHY,
            EXPIRES_AT,
            Optional.empty(),
            List.of()));

    Response response = send(fixture.handler, "GET", "/_resolve/site.dir", Map.of());

    assertEquals(200, response.status());
    assertEquals(0, fixture.source.calls.size());
    assertEquals(true, text(response).contains("\"endpoint\":\"https://stored.example\""));
  }

  private static void repeatedResolveAsksPublisherAgainWithoutPersistence(Path databaseFile) {
    Fixture fixture = fixture(databaseFile, (request, endpoint) -> true);
    fixture.publish("site.dir", 1, EXPIRES_AT);
    fixture.source.lease =
        Optional.of(
            new OnDemandLease(
                "site.dir", TunnelProvider.CLOUDFLARE_QUICK, "https://one.example", 1, EXPIRES_AT));
    assertEquals(200, send(fixture.handler, "GET", "/_resolve/site.dir", Map.of()).status());
    fixture.source.lease =
        Optional.of(
            new OnDemandLease(
                "site.dir", TunnelProvider.PINGGY, "https://two.example", 2, EXPIRES_AT));
    Response second = send(fixture.handler, "GET", "/_resolve/site.dir", Map.of());

    assertEquals(200, second.status());
    assertEquals(2, fixture.source.calls.size());
    assertEquals(true, text(second).contains("\"endpoint\":\"https://two.example\""));
    assertEquals(Optional.empty(), fixture.endpoints.findByService("site.dir"));
  }

  private static ResolutionRoutes legacyHandler(Fixture fixture) {
    return new ResolutionRoutes(
        fixture.endpoints, fixture.authorizer, fixture.routes, fixture.audit, fixture.clock::get);
  }

  private static Fixture fixture(Path databaseFile, EndpointAuthorizer authorizer) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    AtomicLong clock = new AtomicLong(NOW);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    SqliteRouteDao routes = new SqliteRouteDao(database);
    SqliteAuditDao audit = new SqliteAuditDao(database);
    SqlitePublishedNameDao names = new SqlitePublishedNameDao(database);
    FakeSource source = new FakeSource();
    ResolutionRoutes handler =
        new ResolutionRoutes(endpoints, authorizer, routes, audit, clock::get, names, source);
    return new Fixture(handler, endpoints, routes, audit, names, clock, source, authorizer);
  }

  private static Response send(
      ResolutionRoutes handler, String method, String path, Map<String, String> headers) {
    return handler.handle(new Request(method, path, headers, new byte[0]));
  }

  private static String text(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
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

  private record SourceCall(String gadget, String service, long timeoutMillis) {}

  private static final class FakeSource implements OnDemandLeaseSource {
    final List<SourceCall> calls = new ArrayList<>();
    Optional<OnDemandLease> lease = Optional.empty();

    @Override
    public Optional<OnDemandLease> request(String gadget, String service, long timeoutMillis) {
      calls.add(new SourceCall(gadget, service, timeoutMillis));
      return lease;
    }
  }

  private static final class Fixture {
    final ResolutionRoutes handler;
    final SqliteEndpointDao endpoints;
    final SqliteRouteDao routes;
    final SqliteAuditDao audit;
    final SqlitePublishedNameDao names;
    final AtomicLong clock;
    final FakeSource source;
    final EndpointAuthorizer authorizer;

    Fixture(
        ResolutionRoutes handler,
        SqliteEndpointDao endpoints,
        SqliteRouteDao routes,
        SqliteAuditDao audit,
        SqlitePublishedNameDao names,
        AtomicLong clock,
        FakeSource source,
        EndpointAuthorizer authorizer) {
      this.handler = handler;
      this.endpoints = endpoints;
      this.routes = routes;
      this.audit = audit;
      this.names = names;
      this.clock = clock;
      this.source = source;
      this.authorizer = authorizer;
    }

    void publish(String name, long generation, long expiresAt) {
      names.register(name, "127.0.0.1:8080", GADGET, generation, expiresAt, clock.get());
    }
  }
}
