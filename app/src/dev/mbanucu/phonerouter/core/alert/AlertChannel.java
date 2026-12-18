package dev.mbanucu.phonerouter.core.alert;

import java.io.IOException;
import java.util.Optional;

/**
 * One alert delivery plugin behind the alert-channel SPI. A channel that is unavailable declares it
 * in {@link #capabilities()} and rejects every event fail-closed.
 */
public interface AlertChannel {
  AlertChannelKind kind();

  AlertChannelCapabilities capabilities();

  /**
   * Returns why this channel cannot deliver alerts, or empty when viable. An exception thrown here
   * is treated as a rejection by the selector.
   */
  default Optional<String> rejection(AlertEvent event) {
    if (event == null) {
      throw new IllegalArgumentException("event must not be null");
    }
    if (!capabilities().available()) {
      return Optional.of("unavailable");
    }
    return Optional.empty();
  }

  void deliver(AlertEvent event) throws IOException;
}
