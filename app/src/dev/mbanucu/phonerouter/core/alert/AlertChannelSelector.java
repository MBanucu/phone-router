package dev.mbanucu.phonerouter.core.alert;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Selects alert channels by walking the severity route, skipping unregistered, unavailable or
 * rejecting channels and falling back to the next viable one.
 */
public final class AlertChannelSelector {
  private final AlertChannelRegistry registry;

  public AlertChannelSelector(AlertChannelRegistry registry) {
    if (registry == null) {
      throw new IllegalArgumentException("registry must not be null");
    }
    this.registry = registry;
  }

  public AlertSelection select(AlertStrategy strategy, AlertEvent event) {
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    if (event == null) {
      throw new IllegalArgumentException("event must not be null");
    }
    List<AlertChannel> viable = new ArrayList<>();
    List<String> skipped = new ArrayList<>();
    for (AlertChannelKind kind : strategy.route(event.severity())) {
      Optional<String> rejection = rejection(kind, event);
      if (rejection.isPresent()) {
        skipped.add(kind.wireValue() + " (" + rejection.get() + ")");
      } else {
        viable.add(registry.require(kind));
      }
    }
    return new AlertSelection(viable, reason(viable, skipped));
  }

  private Optional<String> rejection(AlertChannelKind kind, AlertEvent event) {
    Optional<AlertChannel> found = registry.find(kind);
    if (found.isEmpty()) {
      return Optional.of("not registered");
    }
    try {
      return found.get().rejection(event);
    } catch (RuntimeException error) {
      String message = error.getMessage();
      return Optional.of(
          "rejection error" + (message == null || message.isBlank() ? "" : ": " + message));
    }
  }

  private static String reason(List<AlertChannel> viable, List<String> skipped) {
    String decision =
        viable.isEmpty()
            ? "no viable alert channel"
            : "selected " + viable.get(0).kind().wireValue();
    if (skipped.isEmpty()) {
      return decision;
    }
    return decision + "; skipped " + String.join(", ", skipped);
  }
}
