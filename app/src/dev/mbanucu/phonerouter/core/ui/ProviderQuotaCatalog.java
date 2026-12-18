package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** Joins registered provider capabilities and health with current endpoint counts. */
public final class ProviderQuotaCatalog {
  private final TunnelProviderRegistry registry;
  private final SqliteEndpointDao endpoints;

  public ProviderQuotaCatalog(TunnelProviderRegistry registry, SqliteEndpointDao endpoints) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
  }

  public ProviderQuotaSnapshot snapshot() {
    Map<String, List<Endpoint>> endpointsByProvider = new HashMap<>();
    for (Endpoint endpoint : endpoints.findAll()) {
      endpointsByProvider
          .computeIfAbsent(endpoint.provider().wireValue(), ignored -> new ArrayList<>())
          .add(endpoint);
    }
    Map<String, TunnelCapabilities> capabilitiesByProvider = capabilitiesByProvider();
    Map<String, EndpointHealth> registeredHealth = registeredHealth();
    TreeSet<String> names = new TreeSet<>();
    names.addAll(capabilitiesByProvider.keySet());
    names.addAll(endpointsByProvider.keySet());
    List<ProviderQuotaEntry> entries = new ArrayList<>();
    for (String name : names) {
      List<Endpoint> providerEndpoints = endpointsByProvider.getOrDefault(name, List.of());
      entries.add(
          new ProviderQuotaEntry(
              name,
              providerEndpoints.size(),
              Optional.ofNullable(capabilitiesByProvider.get(name)),
              combineHealth(registeredHealth.get(name), providerEndpoints)));
    }
    return new ProviderQuotaSnapshot(entries);
  }

  private Map<String, TunnelCapabilities> capabilitiesByProvider() {
    Map<String, TunnelCapabilities> baseByProvider = new HashMap<>();
    Map<String, Set<TunnelProtocol>> protocolsByProvider = new HashMap<>();
    for (TunnelProviderPlugin plugin : registry.protocolVariants()) {
      String name = plugin.id().wireValue();
      TunnelCapabilities capabilities = plugin.capabilities();
      baseByProvider.putIfAbsent(name, capabilities);
      protocolsByProvider
          .computeIfAbsent(name, ignored -> new LinkedHashSet<>())
          .addAll(capabilities.protocols());
    }
    Map<String, TunnelCapabilities> merged = new HashMap<>();
    for (Map.Entry<String, TunnelCapabilities> entry : baseByProvider.entrySet()) {
      TunnelCapabilities base = entry.getValue();
      Set<TunnelProtocol> protocols = protocolsByProvider.get(entry.getKey());
      merged.put(
          entry.getKey(),
          protocols.equals(base.protocols())
              ? base
              : new TunnelCapabilities(
                  protocols,
                  base.addressShape(),
                  base.lifetime(),
                  base.expiryKnown(),
                  base.interstitial(),
                  base.authModes(),
                  base.runner(),
                  base.quotaNotes()));
    }
    return merged;
  }

  private Map<String, EndpointHealth> registeredHealth() {
    Map<String, EndpointHealth> health = new HashMap<>();
    for (TunnelProvider provider : registry.providerIds()) {
      health.put(provider.wireValue(), providerHealth(provider));
    }
    return health;
  }

  private EndpointHealth providerHealth(TunnelProvider provider) {
    EndpointHealth combined = EndpointHealth.UNKNOWN;
    for (TunnelProtocol protocol : TunnelProtocol.values()) {
      if (registry.find(provider, protocol).isEmpty()) {
        continue;
      }
      EndpointHealth health = registry.health(provider, protocol);
      if (health == EndpointHealth.UNHEALTHY) {
        return EndpointHealth.UNHEALTHY;
      }
      if (health == EndpointHealth.HEALTHY) {
        combined = EndpointHealth.HEALTHY;
      }
    }
    return combined;
  }

  private static EndpointHealth combineHealth(
      EndpointHealth registered, List<Endpoint> providerEndpoints) {
    EndpointHealth combined = registered == null ? EndpointHealth.UNKNOWN : registered;
    boolean anyHealthy = false;
    for (Endpoint endpoint : providerEndpoints) {
      if (endpoint.health() == EndpointHealth.UNHEALTHY) {
        return EndpointHealth.UNHEALTHY;
      }
      if (endpoint.health() == EndpointHealth.HEALTHY) {
        anyHealthy = true;
      }
    }
    if (combined != EndpointHealth.UNHEALTHY && anyHealthy) {
      return EndpointHealth.HEALTHY;
    }
    return combined;
  }
}
