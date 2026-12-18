package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/** Joins registered provider capabilities with current endpoint counts into a quota snapshot. */
public final class ProviderQuotaCatalog {
  private final TunnelProviderRegistry registry;
  private final SqliteEndpointDao endpoints;

  public ProviderQuotaCatalog(TunnelProviderRegistry registry, SqliteEndpointDao endpoints) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
  }

  public ProviderQuotaSnapshot snapshot() {
    Map<String, Integer> activeByProvider = new HashMap<>();
    for (Endpoint endpoint : endpoints.findAll()) {
      activeByProvider.merge(endpoint.provider().wireValue(), 1, Integer::sum);
    }
    Map<String, TunnelCapabilities> capabilitiesByProvider = capabilitiesByProvider();
    TreeSet<String> names = new TreeSet<>();
    names.addAll(capabilitiesByProvider.keySet());
    names.addAll(activeByProvider.keySet());
    List<ProviderQuotaEntry> entries = new ArrayList<>();
    for (String name : names) {
      entries.add(
          new ProviderQuotaEntry(
              name,
              activeByProvider.getOrDefault(name, 0),
              Optional.ofNullable(capabilitiesByProvider.get(name))));
    }
    return new ProviderQuotaSnapshot(entries);
  }

  private Map<String, TunnelCapabilities> capabilitiesByProvider() {
    Map<String, TunnelCapabilities> capabilities = new HashMap<>();
    for (TunnelProvider provider : registry.providerIds()) {
      registry
          .find(provider)
          .ifPresent(plugin -> capabilities.put(provider.wireValue(), plugin.capabilities()));
    }
    return capabilities;
  }
}
