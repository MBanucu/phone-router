package dev.mbanucu.phonerouter.core.events;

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
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests: a slow event subscriber cannot block event publishing or endpoint flips. */
public final class EventHubSlowSubscriberTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  public static void main(String[] args) throws Exception {
    slowSubscriberDoesNotBlockFlip();
    System.out.println("PASS EventHubSlowSubscriberTest");
  }

  private static void slowSubscriberDoesNotBlockFlip() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-slow-subscriber-test");
    ExecutorService executor = Executors.newSingleThreadExecutor();
    CountDownLatch slowEntered = new CountDownLatch(1);
    CountDownLatch releaseSlow = new CountDownLatch(1);
    AtomicInteger slowDelivered = new AtomicInteger();
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("slow.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      EventHub hub = new EventHub();
      List<String> fastEvents = new CopyOnWriteArrayList<>();
      EventHub.Subscription slow =
          hub.subscribe(
              Set.of("herdr"),
              json -> {
                slowDelivered.incrementAndGet();
                slowEntered.countDown();
                try {
                  releaseSlow.await();
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  throw new IOException("slow subscriber interrupted", interrupted);
                }
              });
      EventHub.Subscription fast = hub.subscribe(Set.of("herdr"), fastEvents::add);
      SqliteEndpointDao endpoints = new SqliteEndpointDao(database, hub);
      endpoints.flip(endpoint("https://one.example"));

      Future<Endpoint> flip =
          executor.submit(() -> endpoints.flip(endpoint("https://two.example")));
      long startedAt = System.nanoTime();
      Endpoint stored;
      try {
        stored = flip.get(1, TimeUnit.SECONDS);
      } catch (TimeoutException blocked) {
        releaseSlow.countDown();
        flip.get(2, TimeUnit.SECONDS);
        throw new AssertionError("slow subscriber blocked endpoint flip/publish");
      } finally {
        releaseSlow.countDown();
      }
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

      assertTrue(slowEntered.await(1, TimeUnit.SECONDS), "slow subscriber should be invoked");
      assertEquals(2L, stored.generation());
      assertTrue(elapsedMillis < 1_000L, "flip took too long: " + elapsedMillis + " ms");
      waitForEvent(fastEvents, "https://two.example");
      slow.close();
      fast.close();
    } finally {
      releaseSlow.countDown();
      executor.shutdownNow();
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(path);
        }
      }
    }
  }

  private static void waitForEvent(List<String> events, String requiredEndpoint) throws Exception {
    long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
    while (System.nanoTime() < limit) {
      for (String event : events) {
        if (event.contains(requiredEndpoint) && event.contains("\"generation\":2")) {
          return;
        }
      }
      Thread.sleep(10);
    }
    throw new AssertionError("fast subscriber did not receive event: " + events);
  }

  private static Endpoint endpoint(String address) {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of());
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
