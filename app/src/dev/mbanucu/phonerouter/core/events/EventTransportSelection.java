package dev.mbanucu.phonerouter.core.events;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Transport selection outcome: viable transports in fallback order plus a reason. */
public record EventTransportSelection(List<EventTransport> viableTransports, String reason) {

  public EventTransportSelection {
    if (viableTransports == null) {
      throw new IllegalArgumentException("viableTransports must not be null");
    }
    List<EventTransport> ordered = new ArrayList<>();
    for (EventTransport transport : viableTransports) {
      if (transport == null) {
        throw new IllegalArgumentException("viable transport must not be null");
      }
      ordered.add(transport);
    }
    viableTransports = List.copyOf(ordered);
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("reason must not be blank");
    }
    reason = reason.strip();
  }

  public Optional<EventTransport> chosen() {
    return viableTransports.isEmpty() ? Optional.empty() : Optional.of(viableTransports.get(0));
  }
}
