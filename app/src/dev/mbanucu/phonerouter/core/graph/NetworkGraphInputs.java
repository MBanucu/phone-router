package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.PublishedName;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import java.util.List;
import java.util.Optional;

/** Directory facts from which one network graph snapshot is assembled. */
public record NetworkGraphInputs(
    List<Route> routes,
    List<Endpoint> endpoints,
    List<Gadget> gadgets,
    List<PublishedName> publishedNames,
    List<ManagedService> managedServices,
    List<ProviderObservation> providers,
    List<GadgetPresence> presence,
    Optional<GraphQuota> ngrokQuota) {

  public NetworkGraphInputs {
    routes = List.copyOf(GraphValidation.require(routes, "routes"));
    endpoints = List.copyOf(GraphValidation.require(endpoints, "endpoints"));
    gadgets = List.copyOf(GraphValidation.require(gadgets, "gadgets"));
    publishedNames = List.copyOf(GraphValidation.require(publishedNames, "publishedNames"));
    managedServices = List.copyOf(GraphValidation.require(managedServices, "managedServices"));
    providers = List.copyOf(GraphValidation.require(providers, "providers"));
    presence = List.copyOf(GraphValidation.require(presence, "presence"));
    GraphValidation.require(ngrokQuota, "ngrokQuota");
  }
}
