package dev.mbanucu.phonerouter.core.webhook;

import dev.mbanucu.phonerouter.core.events.EndpointEvent;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.io.IOException;
import java.net.InetAddress;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** JVM test: a slow webhook receiver cannot block the event publisher/flip thread. */
public final class WebhookNotifierSlowTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    slowWebhookDoesNotBlockPublish();
    System.out.println("PASS WebhookNotifierSlowTest");
  }

  private static void slowWebhookDoesNotBlockPublish() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          entered.countDown();
          try {
            release.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("webhook interrupted", interrupted);
          }
          return new WebhookResult(200);
        };
    WebhookDelivery delivery =
        new WebhookDelivery(
            transport,
            new WebhookTargetGuard(
                host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")}),
            new WebhookRetryPolicy(1, 1, 1),
            Thread::sleep);
    WebhookNotifier notifier = new WebhookNotifier(delivery);
    notifier.subscribe(new WebhookSubscription("herdr", "https://example.com/hook", "secret"));
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<?> publish =
          executor.submit(
              () -> notifier.publish(new EndpointEvent(1, "endpoint.changed", endpoint(), NOW)));
      try {
        publish.get(1, TimeUnit.SECONDS);
      } catch (TimeoutException blocked) {
        release.countDown();
        publish.get(2, TimeUnit.SECONDS);
        throw new AssertionError("slow webhook blocked the event publish");
      }
      entered.await(1, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  private static Endpoint endpoint() {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        NOW,
        NOW + 300_000L,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of());
  }
}
