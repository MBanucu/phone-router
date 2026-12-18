package dev.mbanucu.phonerouter.core.tunnel;

/** Verifies that a started tunnel carries traffic to its service before it becomes primary. */
@FunctionalInterface
public interface TunnelHealthProbe {
  /** Returns true when the tunnel's public address reaches the service. */
  boolean isHealthy(String address);
}
