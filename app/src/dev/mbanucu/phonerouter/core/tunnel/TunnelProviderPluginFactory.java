package dev.mbanucu.phonerouter.core.tunnel;

/** Creates a fresh tunnel provider plugin instance for each tunnel lifecycle. */
@FunctionalInterface
public interface TunnelProviderPluginFactory {
  TunnelProviderPlugin create();
}
