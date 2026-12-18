package dev.mbanucu.phonerouter.core.alert;

import java.util.logging.Logger;

/** Always-available fallback channel that writes the safe alert payload to the local log. */
public final class LogOnlyAlertChannel implements AlertChannel {
  private static final Logger LOGGER = Logger.getLogger(LogOnlyAlertChannel.class.getName());
  private static final AlertChannelCapabilities CAPABILITIES =
      new AlertChannelCapabilities(true, "writes the alert payload to the local log");

  @Override
  public AlertChannelKind kind() {
    return AlertChannelKind.LOG_ONLY;
  }

  @Override
  public AlertChannelCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public void deliver(AlertEvent event) {
    if (event == null) {
      throw new IllegalArgumentException("event must not be null");
    }
    LOGGER.info("alert " + event.toJson());
  }
}
