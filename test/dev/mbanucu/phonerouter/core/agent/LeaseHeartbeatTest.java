package dev.mbanucu.phonerouter.core.agent;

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
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for renewing a tunnel lease from agent heartbeats. */
public final class LeaseHeartbeatTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long LEASE_MILLIS = 15 * 60 * 1000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-lease-heartbeat-test");
    try {
      renewExtendsLeaseAndUpdatesHealth(directory.resolve("renew.db"));
      renewRejectsStaleGeneration(directory.resolve("stale.db"));
      renewRejectsUnknownService(directory.resolve("unknown.db"));
      renewRejectsExpiredLease(directory.resolve("expired.db"));
      rejectsNonPositiveLeaseWindow(directory.resolve("window.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS LeaseHeartbeatTest");
  }

  private static void renewExtendsLeaseAndUpdatesHealth(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(endpoint("herdr", 1L, NOW + 60_000L));
    LeaseHeartbeat heartbeat = new LeaseHeartbeat(endpoints, LEASE_MILLIS, () -> NOW);

    Optional<Endpoint> renewed =
        heartbeat.renew(new HeartbeatMessage("herdr", 1L, EndpointHealth.HEALTHY));

    assertEquals(Optional.of(expectedRenewed(NOW + LEASE_MILLIS)), renewed);
    assertEquals(renewed, endpoints.findByService("herdr"));
  }

  private static void renewRejectsStaleGeneration(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(endpoint("herdr", 1L, NOW + 60_000L));
    endpoints.flip(endpoint("herdr", 2L, NOW + 60_000L));
    LeaseHeartbeat heartbeat = new LeaseHeartbeat(endpoints, LEASE_MILLIS, () -> NOW);

    Optional<Endpoint> renewed =
        heartbeat.renew(new HeartbeatMessage("herdr", 1L, EndpointHealth.HEALTHY));

    assertEquals(Optional.empty(), renewed);
    Endpoint stored = endpoints.findByService("herdr").orElseThrow();
    assertEquals(2L, stored.generation());
    assertEquals(NOW + 60_000L, stored.leaseExpiresAt());
    assertEquals(EndpointHealth.UNKNOWN, stored.health());
  }

  private static void renewRejectsUnknownService(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    LeaseHeartbeat heartbeat = new LeaseHeartbeat(endpoints, LEASE_MILLIS, () -> NOW);

    Optional<Endpoint> renewed =
        heartbeat.renew(new HeartbeatMessage("missing", 1L, EndpointHealth.HEALTHY));

    assertEquals(Optional.empty(), renewed);
  }

  private static void renewRejectsExpiredLease(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(endpoint("herdr", 1L, NOW));
    LeaseHeartbeat heartbeat = new LeaseHeartbeat(endpoints, LEASE_MILLIS, () -> NOW);

    Optional<Endpoint> renewed =
        heartbeat.renew(new HeartbeatMessage("herdr", 1L, EndpointHealth.HEALTHY));

    assertEquals(Optional.empty(), renewed);
    Endpoint stored = endpoints.findByService("herdr").orElseThrow();
    assertEquals(NOW, stored.leaseExpiresAt());
    assertEquals(EndpointHealth.UNKNOWN, stored.health());
  }

  private static void rejectsNonPositiveLeaseWindow(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);

    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class, () -> new LeaseHeartbeat(endpoints, 0L, () -> NOW));

    assertContains("leaseMillis", error.getMessage());
  }

  private static SqliteEndpointDao openDao(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    return new SqliteEndpointDao(database);
  }

  private static Endpoint endpoint(String service, long generation, long leaseExpiresAt) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://one.example",
        generation,
        NOW - 1_000L,
        NOW + 3_600_000L,
        EndpointHealth.UNKNOWN,
        leaseExpiresAt,
        Optional.empty(),
        List.of());
  }

  private static Endpoint expectedRenewed(long leaseExpiresAt) {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://one.example",
        1L,
        NOW - 1_000L,
        NOW + 3_600_000L,
        EndpointHealth.HEALTHY,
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
