package dev.mbanucu.phonerouter.core.events;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Selects a subscriber's event transport by walking its preference list, skipping unavailable,
 * unregistered or capability-rejecting transports and falling back to the next viable one.
 */
public final class EventTransportSelector {
  private final EventTransportRegistry registry;

  public EventTransportSelector(EventTransportRegistry registry) {
    if (registry == null) {
      throw new IllegalArgumentException("registry must not be null");
    }
    this.registry = registry;
  }

  public EventTransportSelection select(
      EventTransportStrategy strategy, EventTransportRequest request) {
    return select(strategy, request, EnumSet.allOf(EventTransportKind.class));
  }

  public EventTransportSelection select(
      EventTransportStrategy strategy,
      EventTransportRequest request,
      Set<EventTransportKind> available) {
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    if (available == null) {
      throw new IllegalArgumentException("available must not be null");
    }
    List<EventTransport> viable = new ArrayList<>();
    List<String> skipped = new ArrayList<>();
    for (EventTransportKind kind : strategy.transports()) {
      Optional<String> rejection = rejection(kind, request, available);
      if (rejection.isPresent()) {
        skipped.add(kind.wireValue() + " (" + rejection.get() + ")");
      } else {
        viable.add(registry.require(kind));
      }
    }
    return new EventTransportSelection(viable, reason(viable, skipped));
  }

  private Optional<String> rejection(
      EventTransportKind kind, EventTransportRequest request, Set<EventTransportKind> available) {
    if (!available.contains(kind)) {
      return Optional.of("unavailable");
    }
    Optional<EventTransport> found = registry.find(kind);
    if (found.isEmpty()) {
      return Optional.of("not registered");
    }
    try {
      return found.get().rejection(request);
    } catch (RuntimeException error) {
      return Optional.of("rejection error" + errorSuffix(error));
    }
  }

  private static String errorSuffix(RuntimeException error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? "" : ": " + message;
  }

  private static String reason(List<EventTransport> viable, List<String> skipped) {
    String decision =
        viable.isEmpty() ? "no viable transport" : "selected " + viable.get(0).kind().wireValue();
    if (skipped.isEmpty()) {
      return decision;
    }
    return decision + "; skipped " + String.join(", ", skipped);
  }
}
