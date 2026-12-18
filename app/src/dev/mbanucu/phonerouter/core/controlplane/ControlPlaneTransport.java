package dev.mbanucu.phonerouter.core.controlplane;

import java.util.Optional;

/**
 * One control-plane transport plugin behind the SPI. Directory reachability is selected through
 * {@link ControlPlaneTransportRegistry} and never names a concrete transport class. Plugins report
 * status only; wiring them never starts an external tunnel or ngrok agent.
 */
public interface ControlPlaneTransport {
  ControlPlaneTransportKind kind();

  ControlPlaneTransportCapabilities capabilities();

  /** Last observed status of this transport; implementations must not start a process here. */
  ControlPlaneTransportStatus status();

  /**
   * Returns why this transport cannot satisfy the reachability requirements, or empty when viable.
   * An exception thrown here is treated as a rejection by the selector.
   */
  default Optional<String> rejection(ControlPlaneTransportRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    ControlPlaneTransportCapabilities capabilities = capabilities();
    if (request.requirePublic()
        && capabilities.reachability() != ControlPlaneReachability.INTERNET) {
      return Optional.of("not internet reachable");
    }
    if (request.requireStableAddress() && !capabilities.stableAddress()) {
      return Optional.of("address not stable");
    }
    return Optional.empty();
  }
}
