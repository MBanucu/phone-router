package dev.mbanucu.phonerouter.core.alert;

import dev.mbanucu.phonerouter.core.webhook.WebhookDelivery;
import dev.mbanucu.phonerouter.core.webhook.WebhookResult;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;

/** Delivers safe alert payloads through the SSRF-guarded, HMAC-signed webhook delivery path. */
public final class WebhookAlertChannel implements AlertChannel {
  private static final AlertChannelCapabilities UNAVAILABLE =
      new AlertChannelCapabilities(
          false, "webhook alert target is not configured; HMAC-signed POST via SSRF guard");
  private static final AlertChannelCapabilities AVAILABLE =
      new AlertChannelCapabilities(true, "HMAC-signed alert POST through the webhook SSRF guard");

  private final WebhookDelivery delivery;
  private final Optional<AlertWebhookTarget> target;

  public WebhookAlertChannel(WebhookDelivery delivery) {
    this(delivery, Optional.empty());
  }

  public WebhookAlertChannel(WebhookDelivery delivery, AlertWebhookTarget target) {
    this(delivery, Optional.of(Objects.requireNonNull(target, "target")));
  }

  private WebhookAlertChannel(WebhookDelivery delivery, Optional<AlertWebhookTarget> target) {
    this.delivery = Objects.requireNonNull(delivery, "delivery");
    this.target = Objects.requireNonNull(target, "target");
  }

  @Override
  public AlertChannelKind kind() {
    return AlertChannelKind.WEBHOOK;
  }

  @Override
  public AlertChannelCapabilities capabilities() {
    return target.isPresent() ? AVAILABLE : UNAVAILABLE;
  }

  @Override
  public void deliver(AlertEvent event) throws IOException {
    if (event == null) {
      throw new IllegalArgumentException("event must not be null");
    }
    AlertWebhookTarget configured =
        target.orElseThrow(() -> new IllegalStateException("webhook alert channel is unavailable"));
    WebhookResult result = delivery.post(configured.url(), configured.secret(), event.toJson());
    if (!result.accepted()) {
      throw new IOException("alert webhook receiver returned HTTP " + result.status());
    }
  }
}
