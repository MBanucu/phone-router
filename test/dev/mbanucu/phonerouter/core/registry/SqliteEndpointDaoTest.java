package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** JVM tests for the SQLite endpoint DAO, run against the sqlite3 CLI. */
public final class SqliteEndpointDaoTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-endpoint-dao-test");
    try {
      flipStoresEndpointAtGenerationOne(directory.resolve("flip-first.db"));
      flipIncrementsGenerationForSameService(directory.resolve("flip-increments.db"));
      flipCountsGenerationsPerService(directory.resolve("flip-per-service.db"));
      findMissingServiceReturnsEmpty(directory.resolve("find-missing.db"));
      flipRoundTripsCandidatesAndFallback(directory.resolve("round-trip.db"));
      flipRollsBackGenerationWhenWriteFails(directory.resolve("rollback.db"));
      flipRejectsStaleGeneration(directory.resolve("fence-stale.db"));
      staleFlipDoesNotAdvanceGeneration(directory.resolve("fence-counter.db"));
      flipRejectsCrossGadgetTakeover(directory.resolve("ownership-flip.db"));
      adoptRejectsCrossGadgetTakeover(directory.resolve("ownership-adopt.db"));
      flipConcurrentSameGenerationExactlyOneWins(directory.resolve("fence-race.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS SqliteEndpointDaoTest");
  }

  private static void flipStoresEndpointAtGenerationOne(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);
    Endpoint proposal = endpoint("herdr", "https://one.example", 1);

    Endpoint stored = dao.flip(proposal);

    assertEquals(endpoint("herdr", "https://one.example", 1), stored);
    assertEquals(Optional.of(stored), dao.findByService("herdr"));
  }

  private static void flipIncrementsGenerationForSameService(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);
    dao.flip(endpoint("herdr", "https://one.example", 1));

    Endpoint stored = dao.flip(endpoint("herdr", "https://two.example", 1));

    assertEquals(endpoint("herdr", "https://two.example", 2), stored);
    assertEquals(Optional.of(stored), dao.findByService("herdr"));
  }

  private static void flipCountsGenerationsPerService(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);
    dao.flip(endpoint("herdr", "https://one.example", 1));
    dao.flip(endpoint("herdr", "https://two.example", 1));

    Endpoint otherService = dao.flip(endpoint("notes", "https://notes.example", 1));

    assertEquals(1L, otherService.generation());
  }

  private static void findMissingServiceReturnsEmpty(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);

    assertEquals(Optional.empty(), dao.findByService("herdr"));
  }

  private static void flipRoundTripsCandidatesAndFallback(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);
    Endpoint withFallback = endpoint("herdr", "https://one.example", 1);
    Endpoint withoutFallback =
        new Endpoint(
            "notes",
            "laptop-agent",
            TunnelProvider.BORE,
            TunnelOwner.SERVICE,
            "bore.pub:2222",
            1,
            1_700_000_000_000L,
            1_700_000_300_000L,
            EndpointHealth.UNKNOWN,
            1_700_000_100_000L,
            Optional.empty(),
            List.of());

    dao.flip(withFallback);
    dao.flip(withoutFallback);

    assertEquals(Optional.of(withFallback), dao.findByService("herdr"));
    assertEquals(Optional.of(withoutFallback), dao.findByService("notes"));
  }

  private static void flipRollsBackGenerationWhenWriteFails(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    applySchema(database);
    rejectEndpointWrites(database, "https://fail.example");
    SqliteEndpointDao dao = new SqliteEndpointDao(database);
    Endpoint first = dao.flip(endpoint("herdr", "https://one.example", 1));

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class,
            () -> dao.flip(endpoint("herdr", "https://fail.example", 1)));

    assertContains("endpoint rejected", error.getMessage());
    assertEquals(Optional.of(first), dao.findByService("herdr"));
    assertEquals(2L, dao.flip(endpoint("herdr", "https://two.example", 1)).generation());
  }

  private static void flipRejectsStaleGeneration(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);
    dao.flip(endpoint("herdr", "https://one.example", 1));
    Endpoint current = dao.flip(endpoint("herdr", "https://two.example", 1));

    StaleGenerationException error =
        assertThrows(
            StaleGenerationException.class,
            () -> dao.flip(endpoint("herdr", "https://stale.example", 1)));

    assertContains("stale generation 1", error.getMessage());
    assertContains("current generation 2", error.getMessage());
    assertEquals(Optional.of(current), dao.findByService("herdr"));
  }

  private static void staleFlipDoesNotAdvanceGeneration(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);
    dao.flip(endpoint("herdr", "https://one.example", 1));
    dao.flip(endpoint("herdr", "https://two.example", 1));
    assertThrows(
        StaleGenerationException.class,
        () -> dao.flip(endpoint("herdr", "https://stale.example", 1)));

    Endpoint next = dao.flip(endpoint("herdr", "https://three.example", 2));

    assertEquals(endpoint("herdr", "https://three.example", 3), next);
  }

  private static void flipConcurrentSameGenerationExactlyOneWins(Path databaseFile)
      throws Exception {
    SqliteEndpointDao dao = new SqliteEndpointDao(synchronizedDatabase(databaseFile));
    dao.flip(endpoint("herdr", "https://one.example", 1));
    int threads = 8;
    CountDownLatch start = new CountDownLatch(1);
    CountDownLatch done = new CountDownLatch(threads);
    List<Endpoint> winners = Collections.synchronizedList(new ArrayList<>());
    AtomicInteger stale = new AtomicInteger();
    AtomicInteger unexpected = new AtomicInteger();
    List<Thread> workers = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      int index = i;
      Thread worker =
          new Thread(() -> {
            try {
              start.await();
              winners.add(dao.flip(endpoint("herdr", "https://proposal-" + index + ".example", 1)));
            } catch (StaleGenerationException expected) {
              stale.incrementAndGet();
            } catch (InterruptedException error) {
              Thread.currentThread().interrupt();
              unexpected.incrementAndGet();
            } catch (RuntimeException error) {
              unexpected.incrementAndGet();
            } finally {
              done.countDown();
            }
          });
      workers.add(worker);
      worker.start();
    }
    start.countDown();
    assertTrue(done.await(10, TimeUnit.SECONDS), "endpoint flip race threads did not finish");
    for (Thread worker : workers) {
      worker.join();
    }

    assertEquals(1, winners.size());
    assertEquals(threads - 1, stale.get());
    assertEquals(0, unexpected.get());
    Endpoint stored = dao.findByService("herdr").orElseThrow();
    assertEquals(2L, stored.generation());
    assertEquals(winners.get(0).endpoint(), stored.endpoint());
  }

  private static SqlDatabase synchronizedDatabase(Path databaseFile) {
    SqliteCliDatabase delegate = new SqliteCliDatabase(databaseFile);
    applySchema(delegate);
    return new SqlDatabase() {
      @Override
      public synchronized int execute(String sql, List<String> arguments) {
        return delegate.execute(sql, arguments);
      }

      @Override
      public synchronized List<SqlRow> query(String sql, List<String> arguments) {
        return delegate.query(sql, arguments);
      }

      @Override
      public synchronized <T> T transaction(Supplier<T> work) {
        return delegate.transaction(work);
      }
    };
  }

  private static void flipRejectsCrossGadgetTakeover(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);
    Endpoint current = dao.flip(endpoint("herdr", "https://one.example", 1));

    OwnershipConflictException error =
        assertThrows(
            OwnershipConflictException.class,
            () ->
                dao.flip(
                    endpoint(
                        "herdr", "other-agent", "https://takeover.example", 1, 80_000_000_000L)));

    assertContains("owned by laptop-agent", error.getMessage());
    assertContains("other-agent", error.getMessage());
    assertEquals(Optional.of(current), dao.findByService("herdr"));
  }

  private static void adoptRejectsCrossGadgetTakeover(Path databaseFile) {
    SqliteEndpointDao dao = openDao(databaseFile);
    Endpoint current = dao.flip(endpoint("herdr", "https://one.example", 1));

    OwnershipConflictException error =
        assertThrows(
            OwnershipConflictException.class,
            () ->
                dao.adopt(
                    endpoint(
                        "herdr", "other-agent", "https://takeover.example", 5, 80_000_000_000L)));

    assertContains("owned by laptop-agent", error.getMessage());
    assertEquals(Optional.of(current), dao.findByService("herdr"));
  }

  private static void rejectEndpointWrites(SqliteCliDatabase database, String rejectedEndpoint) {
    String quoted = "'" + rejectedEndpoint.replace("'", "''") + "'";
    for (String event : List.of("INSERT", "UPDATE")) {
      database.execute(
          "CREATE TRIGGER reject_bad_endpoint_"
              + event.toLowerCase()
              + " BEFORE "
              + event
              + " ON "
              + RegistrySchema.ENDPOINTS_TABLE
              + " WHEN NEW.endpoint = "
              + quoted
              + " BEGIN SELECT RAISE(ABORT, 'endpoint rejected'); END",
          List.of());
    }
  }

  private static SqliteEndpointDao openDao(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    applySchema(database);
    return new SqliteEndpointDao(database);
  }

  private static void applySchema(SqliteCliDatabase database) {
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
  }

  private static Endpoint endpoint(String service, String address, long generation) {
    return endpoint(service, "laptop-agent", address, generation, 4_000_000_000_000L);
  }

  private static Endpoint endpoint(
      String service, String gadget, String address, long generation, long issuedAt) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        generation,
        issuedAt,
        issuedAt + 300_000L,
        EndpointHealth.HEALTHY,
        issuedAt + 100_000L,
        Optional.of("https://fallback.example"),
        List.of(
            new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, issuedAt + 300_000L),
            new Candidate(
                CandidateKind.LOOPBACK, "http://127.0.0.1:7681", 60, issuedAt + 300_000L)));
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
