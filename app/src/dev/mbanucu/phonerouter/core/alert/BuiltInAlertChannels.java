package dev.mbanucu.phonerouter.core.alert;

import dev.mbanucu.phonerouter.core.webhook.WebhookDelivery;
import java.util.Objects;
import java.util.Optional;

/** Production registration of the five alert channel plugins behind the AlertChannel SPI. */
public final class BuiltInAlertChannels {
  private BuiltInAlertChannels() {}

  public static AlertChannelRegistry registry() {
    return build(Optional.empty(), Optional.empty());
  }

  public static AlertChannelRegistry registry(AlertNotificationSink notificationSink) {
    return build(
        Optional.of(Objects.requireNonNull(notificationSink, "notificationSink")),
        Optional.empty());
  }

  public static AlertChannelRegistry registry(AlertWebhookTarget webhookTarget) {
    return build(
        Optional.empty(), Optional.of(Objects.requireNonNull(webhookTarget, "webhookTarget")));
  }

  public static AlertChannelRegistry registry(
      AlertNotificationSink notificationSink, AlertWebhookTarget webhookTarget) {
    return build(
        Optional.of(Objects.requireNonNull(notificationSink, "notificationSink")),
        Optional.of(Objects.requireNonNull(webhookTarget, "webhookTarget")));
  }

  private static AlertChannelRegistry build(
      Optional<AlertNotificationSink> notificationSink,
      Optional<AlertWebhookTarget> webhookTarget) {
    AlertChannelRegistry registry = new AlertChannelRegistry();
    registry.register(
        notificationSink.isPresent()
            ? new AndroidNotificationAlertChannel(notificationSink.get())
            : new AndroidNotificationAlertChannel());
    registry.register(
        webhookTarget.isPresent()
            ? new WebhookAlertChannel(new WebhookDelivery(), webhookTarget.get())
            : new WebhookAlertChannel(new WebhookDelivery()));
    registry.register(new EmailAlertChannel());
    registry.register(new NtfyAlertChannel());
    registry.register(new LogOnlyAlertChannel());
    return registry;
  }
}
