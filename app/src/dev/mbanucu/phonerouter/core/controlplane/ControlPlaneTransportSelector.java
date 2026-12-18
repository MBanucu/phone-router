package dev.mbanucu.phonerouter.core.controlplane;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Selects a directory control-plane transport by walking its preference chain, skipping
 * unavailable, unregistered, unhealthy or capability-rejecting transports and falling back to the
 * next viable one. A transport whose status check throws fails closed as skipped.
 */
public final class ControlPlaneTransportSelector {
  private final ControlPlaneTransportRegistry registry;

  public ControlPlaneTransportSelector(ControlPlaneTransportRegistry registry) {
    if (registry == null) {
      throw new IllegalArgumentException("registry must not be null");
    }
    this.registry = registry;
  }

  public ControlPlaneTransportSelection select(
      ControlPlaneTransportStrategy strategy, ControlPlaneTransportRequest request) {
    return select(strategy, request, EnumSet.allOf(ControlPlaneTransportKind.class));
  }

  public ControlPlaneTransportSelection select(
      ControlPlaneTransportStrategy strategy,
      ControlPlaneTransportRequest request,
      Set<ControlPlaneTransportKind> available) {
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    if (available == null) {
      throw new IllegalArgumentException("available must not be null");
    }
    List<ControlPlaneTransport> viable = new ArrayList<>();
    List<String> skipped = new ArrayList<>();
    for (ControlPlaneTransportKind kind : strategy.transports()) {
      Optional<String> rejection = rejection(kind, request, available);
      if (rejection.isPresent()) {
        skipped.add(kind.wireValue() + " (" + rejection.get() + ")");
      } else {
        viable.add(registry.require(kind));
      }
    }
    return new ControlPlaneTransportSelection(viable, reason(viable, skipped));
  }

  private Optional<String> rejection(
      ControlPlaneTransportKind kind,
      ControlPlaneTransportRequest request,
      Set<ControlPlaneTransportKind> available) {
    if (!available.contains(kind)) {
      return Optional.of("unavailable");
    }
    Optional<ControlPlaneTransport> found = registry.find(kind);
    if (found.isEmpty()) {
      return Optional.of("not registered");
    }
    ControlPlaneTransport transport = found.get();
    Optional<String> statusRejection = statusRejection(transport);
    if (statusRejection.isPresent()) {
      return statusRejection;
    }
    try {
      return transport.rejection(request);
    } catch (RuntimeException error) {
      return Optional.of("rejection error" + errorSuffix(error));
    }
  }

  private static Optional<String> statusRejection(ControlPlaneTransport transport) {
    ControlPlaneTransportStatus status;
    try {
      status = transport.status();
    } catch (RuntimeException error) {
      return Optional.of("status error" + errorSuffix(error));
    }
    if (status == null) {
      return Optional.of("status error: null status");
    }
    if (status.health() == EndpointHealth.UNHEALTHY) {
      return Optional.of("unhealthy: " + status.detail());
    }
    return Optional.empty();
  }

  private static String errorSuffix(RuntimeException error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? "" : ": " + message;
  }

  private static String reason(List<ControlPlaneTransport> viable, List<String> skipped) {
    String decision =
        viable.isEmpty() ? "no viable transport" : "selected " + viable.get(0).kind().wireValue();
    if (skipped.isEmpty()) {
      return decision;
    }
    return decision + "; skipped " + String.join(", ", skipped);
  }
}
