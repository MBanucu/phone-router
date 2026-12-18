package dev.mbanucu.phonerouter.core.controlplane;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;

/** Reported health and short detail of one control-plane transport. */
public record ControlPlaneTransportStatus(EndpointHealth health, String detail) {

  public ControlPlaneTransportStatus {
    if (health == null) {
      throw new IllegalArgumentException("health must not be null");
    }
    if (detail == null || detail.isBlank()) {
      throw new IllegalArgumentException("detail must not be blank");
    }
    detail = detail.strip();
  }

  public static ControlPlaneTransportStatus healthy(String detail) {
    return new ControlPlaneTransportStatus(EndpointHealth.HEALTHY, detail);
  }

  public static ControlPlaneTransportStatus unhealthy(String detail) {
    return new ControlPlaneTransportStatus(EndpointHealth.UNHEALTHY, detail);
  }

  public static ControlPlaneTransportStatus unknown(String detail) {
    return new ControlPlaneTransportStatus(EndpointHealth.UNKNOWN, detail);
  }

  /** Maps a wrapped tunnel runner's health to a control-plane status without starting it. */
  public static ControlPlaneTransportStatus forRunner(String label, EndpointHealth health) {
    if (label == null || label.isBlank()) {
      throw new IllegalArgumentException("label must not be blank");
    }
    if (health == null) {
      throw new IllegalArgumentException("health must not be null");
    }
    String name = label.strip();
    return switch (health) {
      case HEALTHY -> healthy(name + " runner healthy");
      case UNHEALTHY -> unhealthy(name + " runner unhealthy");
      case UNKNOWN -> unknown(name + " runner not started");
    };
  }
}
