package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.io.IOException;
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

/** JVM test: per-subscriber queues are bounded and drop events on overflow. */
public final class EventHubOverflowTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    slowSubscriberQueueIsBoundedAndDropsOverflow();
    System.out.println("PASS EventHubOverflowTest");
  }

  private static void slowSubscriberQueueIsBoundedAndDropsOverflow() throws Exception {
    EventHub hub = new EventHub();
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger slowDelivered = new AtomicInteger();
    EventHub.Subscription slow =
        hub.subscribe(
            Set.of("herdr"),
            json -> {
              slowDelivered.incrementAndGet();
              entered.countDown();
              try {
                release.await();
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("slow subscriber interrupted", interrupted);
              }
            });
    List<String> fastReceived = new CopyOnWriteArrayList<>();
    EventHub.Subscription fast = hub.subscribe(Set.of("herdr"), fastReceived::add);
    int totalEvents = EventHub.MAX_PENDING_EVENTS + 100;
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<?> publishing =
          executor.submit(() -> {
            for (int seq = 1; seq <= totalEvents; seq++) {
              hub.publish(
                  new EndpointEvent(
                      seq,
                      "endpoint.changed",
                      new Endpoint(
                          "herdr",
                          "laptop-agent",
                          TunnelProvider.CLOUDFLARE_QUICK,
                          TunnelOwner.SUPERVISED,
                          "https://endpoint-" + seq + ".example",
                          1,
                          NOW,
                          NOW + 300_000L,
                          EndpointHealth.HEALTHY,
                          NOW + 100_000L,
                          Optional.empty(),
                          List.of()),
                      NOW));
            }
          });
      try {
        publishing.get(2, TimeUnit.SECONDS);
      } catch (TimeoutException blocked) {
        release.countDown();
        publishing.get(2, TimeUnit.SECONDS);
        throw new AssertionError("slow subscriber queue blocked event publishing");
      }
      entered.await(1, TimeUnit.SECONDS);
      release.countDown();
      waitForFastCount(fastReceived, totalEvents);
      waitForSlowDrain(slowDelivered);
      int delivered = slowDelivered.get();
      if (delivered > EventHub.MAX_PENDING_EVENTS + 1) {
        throw new AssertionError(
            "slow subscriber queue overflow delivered " + delivered + " of " + totalEvents);
      }
    } finally {
      release.countDown();
      slow.close();
      fast.close();
      executor.shutdownNow();
    }
  }

  private static void waitForFastCount(List<String> received, int expected) throws Exception {
    long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    while (received.size() < expected && System.nanoTime() < limit) {
      Thread.sleep(10);
    }
    if (received.size() != expected) {
      throw new AssertionError(
          "fast subscriber expected " + expected + " events but got " + received.size());
    }
  }

  private static void waitForSlowDrain(AtomicInteger delivered) throws Exception {
    long stableSince = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
    while (System.nanoTime() < stableSince) {
      Thread.sleep(20);
    }
  }
}
