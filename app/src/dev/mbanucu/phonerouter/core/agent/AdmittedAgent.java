package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.TunnelOwner;

/** Gadget identity, tunnel owner, and lease granted by manifest admission. */
public record AdmittedAgent(String gadget, TunnelOwner tunnelOwner, TunnelLease lease) {

  public AdmittedAgent {
    if (gadget == null || gadget.isBlank()) {
      throw new IllegalArgumentException("gadget must not be blank");
    }
    if (tunnelOwner == null) {
      throw new IllegalArgumentException("tunnelOwner must not be null");
    }
    if (lease == null) {
      throw new IllegalArgumentException("lease must not be null");
    }
  }
}
