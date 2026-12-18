package dev.mbanucu.phonerouter.core.webhook;

import dev.mbanucu.phonerouter.core.events.EndpointEvent;
import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Sends committed endpoint events to the webhook subscribed for their service. */
public final class WebhookNotifier implements EndpointEventPublisher {
  private static final Logger LOGGER = Logger.getLogger(WebhookNotifier.class.getName());

  private final WebhookDelivery delivery;
  private final Map<String, WebhookSubscription> subscriptions = new ConcurrentHashMap<>();

  public WebhookNotifier(WebhookDelivery delivery) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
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
    try {
      delivery.post(subscription.url(), subscription.secret(), event.toJson());
    } catch (IOException | RuntimeException failure) {
      LOGGER.log(
          Level.WARNING, "webhook delivery failed for service " + subscription.service(), failure);
    }
  }
}
