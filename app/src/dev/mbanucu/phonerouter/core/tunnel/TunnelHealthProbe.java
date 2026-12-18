package dev.mbanucu.phonerouter.core.tunnel;

/** Verifies that a started tunnel carries traffic to its service before it becomes primary. */
@FunctionalInterface
public interface TunnelHealthProbe {
  /** Returns true when the tunnel's public address reaches the service. */
  boolean isHealthy(String address);

  /** Checks one service's tunnel; probes that need the service name override this. */
  default boolean isHealthy(String service, String address) {
    return isHealthy(address);
  }
}
