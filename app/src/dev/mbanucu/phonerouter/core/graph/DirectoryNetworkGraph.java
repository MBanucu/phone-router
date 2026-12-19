package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.SqliteManagedServiceDao;
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Reads live directory storage and providers into one network graph snapshot. */
public final class DirectoryNetworkGraph {
  private final SqliteRouteDao routes;
  private final SqliteEndpointDao endpoints;
  private final SqliteGadgetDao gadgets;
  private final SqlitePublishedNameDao publishedNames;
  private final SqliteManagedServiceDao managedServices;
  private final TunnelProviderRegistry providers;
  private final AgentPresence presence;
  private final GraphQuotaSource quota;
  private final LongSupplier clock;

  public DirectoryNetworkGraph(
      SqliteRouteDao routes,
      SqliteEndpointDao endpoints,
      SqliteGadgetDao gadgets,
      SqlitePublishedNameDao publishedNames,
      SqliteManagedServiceDao managedServices,
      TunnelProviderRegistry providers,
      AgentPresence presence,
      GraphQuotaSource quota,
      LongSupplier clock) {
    this.routes = GraphValidation.require(routes, "routes");
    this.endpoints = GraphValidation.require(endpoints, "endpoints");
    this.gadgets = GraphValidation.require(gadgets, "gadgets");
    this.publishedNames = GraphValidation.require(publishedNames, "publishedNames");
    this.managedServices = GraphValidation.require(managedServices, "managedServices");
    this.providers = GraphValidation.require(providers, "providers");
    this.presence = GraphValidation.require(presence, "presence");
    this.quota = GraphValidation.require(quota, "quota");
    this.clock = GraphValidation.require(clock, "clock");
  }

  public NetworkGraph snapshot() {
    long now = clock.getAsLong();
    List<Gadget> gadgetRows = gadgets.findAll();
    NetworkGraphInputs inputs =
        new NetworkGraphInputs(
            routes.findAll(),
            endpoints.findAll(),
            gadgetRows,
            publishedNames.findAll(),
            managedServices.findAll(),
            providerObservations(),
            gadgetPresence(gadgetRows),
            quota.ngrokQuota());
    return new NetworkGraphBuilder().build(inputs, now);
  }

  private List<GadgetPresence> gadgetPresence(List<Gadget> gadgetRows) {
    List<GadgetPresence> entries = new ArrayList<>();
    for (Gadget gadget : gadgetRows) {
      entries.add(
          new GadgetPresence(
              gadget.name(), presence.connected(gadget.name()), presence.lastSeen(gadget.name())));
    }
    return entries;
  }

  private List<ProviderObservation> providerObservations() {
    List<ProviderObservation> observations = new ArrayList<>();
    for (TunnelProvider provider : providers.providerIds()) {
      Optional<TunnelCapabilities> capabilities =
          providers.find(provider).map(TunnelProviderPlugin::capabilities);
      observations.add(new ProviderObservation(provider, capabilities, registeredHealth(provider)));
    }
    return observations;
  }

  private EndpointHealth registeredHealth(TunnelProvider provider) {
    EndpointHealth combined = EndpointHealth.UNKNOWN;
    for (TunnelProtocol protocol : TunnelProtocol.values()) {
      if (providers.find(provider, protocol).isEmpty()) {
        continue;
      }
      EndpointHealth health = providers.health(provider, protocol);
      if (health == EndpointHealth.UNHEALTHY) {
        return EndpointHealth.UNHEALTHY;
      }
      if (health == EndpointHealth.HEALTHY) {
        combined = EndpointHealth.HEALTHY;
      }
    }
    return combined;
  }
}
