package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;

/** Starts one tunnel provider on the agent side; a spawn failure throws and fails over. */
@FunctionalInterface
public interface ProviderLauncher {
  void launch(TunnelProvider provider);
}
