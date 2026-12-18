package dev.mbanucu.phonerouter.core.health;

import java.time.Duration;

/** Production registration of the built-in health probes behind the HealthProbe SPI. */
public final class BuiltInHealthProbes {
  private BuiltInHealthProbes() {}

  public static HealthProbeRegistry registry() {
    return registry(HealthProbe.DEFAULT_TIMEOUT);
  }

  public static HealthProbeRegistry registry(Duration timeout) {
    HealthProbeRegistry registry = new HealthProbeRegistry();
    registry.register(new HttpStatusProbe(timeout));
    registerRemaining(registry, timeout);
    return registry;
  }

  /**
   * Tunnel health registry: HTTP status below 500 and TCP connect with the same timeout, matching
   * the pre-SPI through-tunnel check semantics.
   */
  public static HealthProbeRegistry tunnelRegistry(Duration timeout) {
    HealthProbeRegistry registry = new HealthProbeRegistry();
    registry.register(HttpStatusProbe.nonServerError(timeout));
    registerRemaining(registry, timeout);
    return registry;
  }

  private static void registerRemaining(HealthProbeRegistry registry, Duration timeout) {
    registry.register(new TcpConnectProbe(timeout));
    registry.register(new SshBannerProbe(timeout));
    registry.register(new WebSocketUpgradeProbe(timeout));
    registry.register(new ProcessAliveProbe(timeout));
    registry.register(new ScriptExitCodeProbe(timeout));
  }
}
