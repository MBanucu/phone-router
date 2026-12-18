package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for withdrawing endpoints when their tunnel lease expires. */
public final class LeaseExpiryTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long LEASE_MILLIS = 15 * 60 * 1000L;
  private static final String TOKEN = "gadget-secret";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-lease-expiry-test");
    try {
      stoppedHeartbeatResolvesNotFoundAfterExpiry(directory.resolve("expiry.db"));
      withdrawExpiredRemovesOnlyExpiredEndpoints(directory.resolve("partial.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS LeaseExpiryTest");
  }

  private static void stoppedHeartbeatResolvesNotFoundAfterExpiry(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", NOW + 60_000L));
    assertEquals(200, resolve(fixture.handler, "herdr").status());

    fixture.heartbeat.renew(new HeartbeatMessage("herdr", 1L, EndpointHealth.HEALTHY));
    fixture.now[0] = NOW + LEASE_MILLIS - 1L;
    assertEquals(200, resolve(fixture.handler, "herdr").status());
    fixture.heartbeat.renew(new HeartbeatMessage("herdr", 1L, EndpointHealth.HEALTHY));

    long extendedExpiry = fixture.now[0] + LEASE_MILLIS;
    fixture.now[0] = extendedExpiry;
    assertEquals(1, fixture.expiry.withdrawExpired());
    Response response = resolve(fixture.handler, "herdr");
    assertEquals(404, response.status());
    assertEquals("Not Found", bodyText(response));
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
  }

  private static void withdrawExpiredRemovesOnlyExpiredEndpoints(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", NOW + 100L));
    fixture.endpoints.flip(endpoint("notes", NOW + 500L));

    fixture.now[0] = NOW + 100L;
    assertEquals(1, fixture.expiry.withdrawExpired());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("herdr"));
    assertEquals(true, fixture.endpoints.findByService("notes").isPresent());

    fixture.now[0] = NOW + 499L;
    assertEquals(0, fixture.expiry.withdrawExpired());
    assertEquals(true, fixture.endpoints.findByService("notes").isPresent());

    fixture.now[0] = NOW + 500L;
    assertEquals(1, fixture.expiry.withdrawExpired());
    assertEquals(Optional.empty(), fixture.endpoints.findByService("notes"));
  }

  private static final class Fixture {
    final long[] now = {NOW};
    final SqliteEndpointDao endpoints;
    final LeaseHeartbeat heartbeat;
    final LeaseExpiry expiry;
    final RouterHandler handler;

    Fixture(SqliteCliDatabase database, SqliteEndpointDao endpoints) {
      this.endpoints = endpoints;
      this.heartbeat = new LeaseHeartbeat(endpoints, LEASE_MILLIS, () -> now[0]);
      this.expiry = new LeaseExpiry(endpoints, () -> now[0]);
      this.handler = new RouterHandler(database, token -> TOKEN.equals(token));
    }
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    return new Fixture(database, new SqliteEndpointDao(database));
  }

  private static Response resolve(RouterHandler handler, String service) throws Exception {
    return handler.handle(
        new Request(
            "GET",
            "/_resolve/" + service,
            Map.of("Authorization", "Bearer " + TOKEN),
            new byte[0]));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static Endpoint endpoint(String service, long leaseExpiresAt) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://one.example",
        1L,
        NOW - 1_000L,
        NOW + 3_600_000L,
        EndpointHealth.UNKNOWN,
        leaseExpiresAt,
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
}
