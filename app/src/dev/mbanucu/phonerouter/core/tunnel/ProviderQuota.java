package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;

/** Whether a tunnel provider still has free quota left for another tunnel. */
@FunctionalInterface
public interface ProviderQuota {
  boolean available(TunnelProvider provider);

  static ProviderQuota allAvailable() {
    return provider -> true;
  }
}
