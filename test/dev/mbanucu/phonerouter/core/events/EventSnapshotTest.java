package dev.mbanucu.phonerouter.core.events;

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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** JVM tests for the events snapshot sent first on subscribe. */
public final class EventSnapshotTest {
  private static final long ISSUED_AT = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;
  private static final long LEASE_EXPIRES_AT = 1_700_000_100_000L;
  private static final String HERDR_SNAPSHOT_JSON =
      "{\"type\":\"snapshot\",\"services\":["
          + "{\"service\":\"herdr\",\"generation\":1,"
          + "\"endpoint\":\"https://herdr.example\",\"provider\":\"cloudflare-quick\","
          + "\"issuedAt\":1700000000000,\"expiresAt\":1700000300000,"
          + "\"health\":\"healthy\",\"fallback\":\"https://fallback.example\","
          + "\"candidates\":["
          + "{\"kind\":\"loopback\",\"address\":\"127.0.0.1:7681\",\"ttl\":60,"
          + "\"expiresAt\":1700000300000},"
          + "{\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\",\"ttl\":60,"
          + "\"expiresAt\":1700000300000}]}]}";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-events-snapshot-test");
    try {
      snapshotIncludesCurrentEndpointForSubscribedService(directory.resolve("current.db"));
      snapshotReportsSubscribedServiceWithoutEndpointAsGenerationZero(
          directory.resolve("absent.db"));
      snapshotOmitsServicesThatWereNotSubscribed(directory.resolve("acl.db"));
      snapshotSortsAndDeduplicatesServices(directory.resolve("ordered.db"));
      snapshotReflectsLatestFlip(directory.resolve("latest.db"));
      snapshotOmitsInternalEndpointFields(directory.resolve("internals.db"));
      snapshotMarksResyncServicesForFallback(directory.resolve("resync.db"));
      snapshotRejectsEmptySubscriptions(directory.resolve("empty.db"));
      snapshotRejectsBlankService(directory.resolve("blank.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS EventSnapshotTest");
  }

  private static void snapshotIncludesCurrentEndpointForSubscribedService(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(herdrEndpoint("https://herdr.example"));

    EventSnapshot snapshot = EventSnapshot.current(endpoints, List.of("herdr"));

    assertEquals(HERDR_SNAPSHOT_JSON, snapshot.toJson());
    assertEquals(1, snapshot.services().size());
    assertEquals("herdr", snapshot.services().get(0).service());
    assertEquals(1L, snapshot.services().get(0).generation());
  }

  private static void snapshotReportsSubscribedServiceWithoutEndpointAsGenerationZero(
      Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);

    EventSnapshot snapshot = EventSnapshot.current(endpoints, List.of("herdr"));

    assertEquals(
        "{\"type\":\"snapshot\",\"services\":[{\"service\":\"herdr\",\"generation\":0}]}",
        snapshot.toJson());
    assertEquals(0L, snapshot.services().get(0).generation());
    assertEquals(Optional.empty(), snapshot.services().get(0).endpoint());
  }

  private static void snapshotOmitsServicesThatWereNotSubscribed(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(herdrEndpoint("https://herdr.example"));
    endpoints.flip(plainEndpoint("notes", "https://notes.example"));

    EventSnapshot snapshot = EventSnapshot.current(endpoints, List.of("herdr"));

    assertEquals(HERDR_SNAPSHOT_JSON, snapshot.toJson());
    assertTrue(!snapshot.toJson().contains("notes"), "snapshot leaked an unsubscribed service");
  }

  private static void snapshotSortsAndDeduplicatesServices(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(herdrEndpoint("https://herdr.example"));
    endpoints.flip(plainEndpoint("notes", "https://notes.example"));

    EventSnapshot snapshot = EventSnapshot.current(endpoints, List.of("notes", "herdr", "herdr"));

    assertEquals(2, snapshot.services().size());
    assertEquals("herdr", snapshot.services().get(0).service());
    assertEquals("notes", snapshot.services().get(1).service());
  }

  private static void snapshotReflectsLatestFlip(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(herdrEndpoint("https://one.example"));
    endpoints.flip(herdrEndpoint("https://two.example"));

    EventSnapshot snapshot = EventSnapshot.current(endpoints, List.of("herdr"));
    String json = snapshot.toJson();

    assertEquals(2L, snapshot.services().get(0).generation());
    assertTrue(json.contains("\"endpoint\":\"https://two.example\""), "latest endpoint missing");
    assertTrue(!json.contains("https://one.example"), "stale endpoint present");
  }

  private static void snapshotOmitsInternalEndpointFields(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(herdrEndpoint("https://herdr.example"));

    String json = EventSnapshot.current(endpoints, List.of("herdr")).toJson();

    assertTrue(!json.contains("gadget"), "snapshot exposed gadget");
    assertTrue(!json.contains("tunnelOwner"), "snapshot exposed tunnelOwner");
    assertTrue(!json.contains("leaseExpiresAt"), "snapshot exposed leaseExpiresAt");
    assertTrue(!json.contains("laptop-agent"), "snapshot exposed gadget name");
  }

  private static void snapshotMarksResyncServicesForFallback(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);
    endpoints.flip(herdrEndpoint("https://herdr.example"));

    EventSnapshot snapshot = EventSnapshot.current(endpoints, List.of("herdr"), Set.of("herdr"));

    assertTrue(snapshot.toJson().contains("\"resync\":true"), "resync flag missing");
    assertTrue(snapshot.services().get(0).resync(), "service entry must carry resync");
  }

  private static void snapshotRejectsEmptySubscriptions(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);

    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () -> EventSnapshot.current(endpoints, Collections.emptyList()));

    assertContains("services", error.getMessage());
  }

  private static void snapshotRejectsBlankService(Path databaseFile) {
    SqliteEndpointDao endpoints = openDao(databaseFile);

    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class, () -> EventSnapshot.current(endpoints, List.of(" ")));

    assertContains("service", error.getMessage());
  }

  private static SqliteEndpointDao openDao(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return new SqliteEndpointDao(database);
  }

  private static Endpoint herdrEndpoint(String address) {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        ISSUED_AT,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        LEASE_EXPIRES_AT,
        Optional.of("https://fallback.example"),
        List.of(
            new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT)));
  }

  private static Endpoint plainEndpoint(String service, String address) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        ISSUED_AT,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        LEASE_EXPIRES_AT,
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

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
