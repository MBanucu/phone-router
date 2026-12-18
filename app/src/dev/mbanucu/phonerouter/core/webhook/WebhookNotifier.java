package dev.mbanucu.phonerouter.core.webhook;

import dev.mbanucu.phonerouter.core.events.EndpointEvent;
import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Sends committed endpoint events to the webhook subscribed for their service. */
public final class WebhookNotifier implements EndpointEventPublisher {
  private static final Logger LOGGER = Logger.getLogger(WebhookNotifier.class.getName());
  private static final int MAX_WORKERS = 4;
  private static final int QUEUE_CAPACITY = 64;

  private final WebhookDelivery delivery;
  private final Map<String, WebhookSubscription> subscriptions;
  private final ExecutorService workers;

  public WebhookNotifier(WebhookDelivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
    this.subscriptions = new java.util.concurrent.ConcurrentHashMap<>();
    AtomicInteger threadIds = new AtomicInteger();
    this.workers =
        new ThreadPoolExecutor(
            MAX_WORKERS,
            MAX_WORKERS,
            30L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY),
            task -> {
              Thread thread = new Thread(task, "webhook-delivery-" + threadIds.incrementAndGet());
              thread.setDaemon(true);
              return thread;
            });
  }

  public void subscribe(WebhookSubscription subscription) {
    Objects.requireNonNull(subscription, "subscription");
    subscriptions.put(subscription.service(), subscription);
  }

  public boolean unsubscribe(String service) {
    return subscriptions.remove(service) != null;
  }

  @Override
  public void publish(EndpointEvent event) {
    Objects.requireNonNull(event, "event");
    WebhookSubscription subscription = subscriptions.get(event.service());
    if (subscription == null) {
      return;
    }
    if (event.hasPrivateEndpoint()) {
      LOGGER.warning(
          "webhook skipped event with private endpoint for service " + subscription.service());
      return;
    }
    String json = event.publicJson();
    try {
      workers.execute(() -> deliver(subscription, json));
    } catch (RejectedExecutionException queueFull) {
      LOGGER.warning(
          "webhook delivery queue full; dropping event for service " + subscription.service());
    }
  }

  private void deliver(WebhookSubscription subscription, String json) {
    try {
      delivery.post(subscription.url(), subscription.secret(), json);
    } catch (IOException | RuntimeException failure) {
      LOGGER.log(
          Level.WARNING, "webhook delivery failed for service " + subscription.service(), failure);
    }
  }
}
