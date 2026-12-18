package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;

/**
 * One tunnel provider plugin behind the tunnel-provider SPI. Services select a provider by id
 * through {@link TunnelProviderRegistry} and never name a concrete implementation.
 */
public interface TunnelProviderPlugin {
  /** Concrete provider id; never {@code AUTO}. */
  TunnelProvider id();

  TunnelCapabilities capabilities();

  /** Starts a tunnel forwarding {@code localPort} and returns its public endpoint. */
  TunnelEndpoint start(int localPort);

  /** Last observed health of this provider's tunnel. */
  EndpointHealth health();

  /** Stops the tunnel and releases its resources. */
  void stop();
}
