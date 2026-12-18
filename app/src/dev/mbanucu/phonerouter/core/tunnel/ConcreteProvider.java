package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;

/** Validates provider ids used by tunnel APIs: present and never {@link TunnelProvider#AUTO}. */
final class ConcreteProvider {
  private ConcreteProvider() {}

  static TunnelProvider require(TunnelProvider provider) {
    if (provider == null) {
      throw new IllegalArgumentException("provider must not be null");
    }
    if (provider == TunnelProvider.AUTO) {
      throw new IllegalArgumentException("AUTO is not a concrete tunnel provider");
    }
    return provider;
  }
}
