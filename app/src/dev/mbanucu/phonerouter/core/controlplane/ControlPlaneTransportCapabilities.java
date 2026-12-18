package dev.mbanucu.phonerouter.core.controlplane;

/**
 * Capability descriptor of one control-plane transport: reachability scope, whether the address is
 * stable across starts, account requirement, DNS TXT pointer need and a short description.
 */
public record ControlPlaneTransportCapabilities(
    ControlPlaneReachability reachability,
    boolean stableAddress,
    boolean requiresAccount,
    boolean dnsPointerRequired,
    String description) {

  public ControlPlaneTransportCapabilities {
    if (reachability == null) {
      throw new IllegalArgumentException("reachability must not be null");
    }
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description must not be blank");
    }
    description = description.strip();
  }
}
