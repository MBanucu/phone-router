package dev.mbanucu.phonerouter.core.alert;

import java.util.Objects;
import java.util.Optional;

/** Android system-notification alert channel backed by a thin Android-free notification sink. */
public final class AndroidNotificationAlertChannel implements AlertChannel {
  public static final String CHANNEL_ID = "phone_router_alerts";
  public static final int NOTIFICATION_ID = 2;

  private static final AlertChannelCapabilities UNAVAILABLE =
      new AlertChannelCapabilities(false, "Android notification sink is not configured");
  private static final AlertChannelCapabilities AVAILABLE =
      new AlertChannelCapabilities(true, "posts alerts as Android system notifications");

  private final Optional<AlertNotificationSink> sink;

  public AndroidNotificationAlertChannel() {
    this(Optional.empty());
  }

  public AndroidNotificationAlertChannel(AlertNotificationSink sink) {
    this(Optional.of(Objects.requireNonNull(sink, "sink")));
  }

  private AndroidNotificationAlertChannel(Optional<AlertNotificationSink> sink) {
    this.sink = Objects.requireNonNull(sink, "sink");
  }

  @Override
  public AlertChannelKind kind() {
    return AlertChannelKind.ANDROID_NOTIFICATION;
  }

  @Override
  public AlertChannelCapabilities capabilities() {
    return sink.isPresent() ? AVAILABLE : UNAVAILABLE;
  }

  @Override
  public void deliver(AlertEvent event) {
    if (event == null) {
      throw new IllegalArgumentException("event must not be null");
    }
    AlertNotificationSink configured =
        sink.orElseThrow(
            () -> new IllegalStateException("android notification alert channel is unavailable"));
    configured.post(
        "phone-router " + event.type().wireValue() + " alert",
        event.service() + ": " + event.reason());
  }
}
