package dev.mbanucu.phonerouter.core.controlplane;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Transport selection outcome: viable transports in fallback order plus a reason. */
public record ControlPlaneTransportSelection(
    List<ControlPlaneTransport> viableTransports, String reason) {

  public ControlPlaneTransportSelection {
    if (viableTransports == null) {
      throw new IllegalArgumentException("viableTransports must not be null");
    }
    List<ControlPlaneTransport> ordered = new ArrayList<>();
    for (ControlPlaneTransport transport : viableTransports) {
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

  public Optional<ControlPlaneTransport> chosen() {
    return viableTransports.isEmpty() ? Optional.empty() : Optional.of(viableTransports.get(0));
  }
}
