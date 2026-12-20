package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.PublishedName;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.TreeSet;

/** Assembles a deterministic directory network graph from directory facts without side effects. */
public final class NetworkGraphBuilder {
  private static final String DEVICE_ID = "device:phone";
  private static final String DIRECTORY_LABEL = "phone directory";
  private static final String UNKNOWN_PROTOCOL = "unknown";

  public NetworkGraph build(NetworkGraphInputs inputs, long now) {
    GraphValidation.require(inputs, "inputs");
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
    Map<String, Route> routes = routesByName(inputs.routes());
    Map<String, Endpoint> endpoints = endpointsByService(inputs.endpoints());
    Map<String, PublishedName> published = publishedByName(inputs.publishedNames());
    Map<String, ManagedService> managed = managedByService(inputs.managedServices());
    Map<String, Gadget> gadgetRows = gadgetsByName(inputs.gadgets());
    Map<String, ProviderObservation> observations = observationsByProvider(inputs.providers());
    Map<String, GadgetPresence> presence = presenceByGadget(inputs.presence());
    TreeSet<String> services = serviceNames(routes, endpoints, published, managed);
    TreeSet<String> sshServices = phoneSshServices(services, routes, published);
    TreeSet<String> gadgetNames = gadgetNames(gadgetRows, endpoints, published, presence);

    LinkedHashMap<String, GraphNode> nodes = new LinkedHashMap<>();
    nodes.put(DEVICE_ID, directoryDevice());
    addGadgetNodes(nodes, gadgetNames, gadgetRows, endpoints, published, presence, now);
    for (Route route : routes.values()) {
      nodes.put(routeNodeId(route.name()), routeNode(route, endpoints.get(route.name())));
    }
    for (String service : services) {
      nodes.put(
          serviceNodeId(service),
          serviceNode(
              service,
              routes.get(service),
              endpoints.get(service),
              published.get(service),
              sshServices.contains(service),
              now));
    }
    for (Endpoint endpoint : endpoints.values()) {
      nodes.put(leaseNodeId(endpoint), leaseNode(endpoint, now));
    }
    for (TunnelProvider provider : referencedProviders(routes, endpoints).values()) {
      nodes.put(
          providerNodeId(provider),
          providerNode(
              provider,
              observations.get(provider.wireValue()),
              anyLiveEndpoint(provider, endpoints, now)));
    }
    TreeSet<String> processServices = processServices(routes, managed, sshServices);
    for (String service : processServices) {
      nodes.put(
          processNodeId(service),
          processNode(
              service,
              routes.get(service),
              managed.get(service),
              endpoints.get(service),
              sshServices.contains(service),
              now));
    }

    List<GraphConnection> connections = new ArrayList<>();
    addAgentConnections(connections, presence);
    addResolveConnections(connections, services, routes, endpoints, sshServices, now);
    addRouteConnections(connections, routes.values(), endpoints);
    addEndpointConnections(connections, endpoints.values(), inputs.ngrokQuota(), now);
    addUpstreamConnections(
        connections, processServices, routes, managed, endpoints, sshServices, now);
    addPublishConnections(connections, published.values(), now);
    connections.sort(
        Comparator.comparingInt((GraphConnection connection) -> connection.kind().ordinal())
            .thenComparing(GraphConnection::id));
    return new NetworkGraph(now, new ArrayList<>(nodes.values()), connections);
  }

  private static GraphNode directoryDevice() {
    return new GraphNode(
        DEVICE_ID,
        GraphNodeKind.DEVICE,
        DIRECTORY_LABEL,
        GraphState.ACTIVE,
        EndpointHealth.UNKNOWN,
        OptionalLong.empty(),
        List.of(new GraphAttribute("role", "directory")));
  }

  private static void addGadgetNodes(
      LinkedHashMap<String, GraphNode> nodes,
      TreeSet<String> gadgetNames,
      Map<String, Gadget> gadgetRows,
      Map<String, Endpoint> endpoints,
      Map<String, PublishedName> published,
      Map<String, GadgetPresence> presence,
      long now) {
    for (String name : gadgetNames) {
      GadgetPresence link = presence.get(name);
      GraphState state;
      if (link != null) {
        state = link.connected() ? GraphState.CONNECTED : GraphState.DISCONNECTED;
      } else {
        state = ownsLive(name, endpoints, published, now) ? GraphState.ACTIVE : GraphState.IDLE;
      }
      List<GraphAttribute> attributes = new ArrayList<>();
      Gadget row = gadgetRows.get(name);
      if (row != null) {
        attributes.add(new GraphAttribute("host", row.provider().wireValue()));
        attributes.add(
            new GraphAttribute("token", row.tokenHash().isPresent() ? "active" : "none"));
      }
      nodes.put(
          gadgetNodeId(name),
          new GraphNode(
              gadgetNodeId(name),
              GraphNodeKind.GADGET,
              name,
              state,
              EndpointHealth.UNKNOWN,
              OptionalLong.empty(),
              attributes));
    }
  }

  private static GraphNode routeNode(Route route, Endpoint endpoint) {
    List<GraphAttribute> attributes = new ArrayList<>();
    attributes.add(new GraphAttribute("publicPath", route.publicPath()));
    attributes.add(new GraphAttribute("upstream", route.upstream()));
    attributes.add(new GraphAttribute("protocol", route.protocol().wireValue()));
    attributes.add(new GraphAttribute("provider", route.provider().wireValue()));
    attributes.add(new GraphAttribute("tunnelProvider", route.tunnelProvider().wireValue()));
    attributes.add(new GraphAttribute("tunnelOwner", route.tunnelOwner().wireValue()));
    attributes.add(new GraphAttribute("auth", route.auth().wireValue()));
    attributes.add(new GraphAttribute("resolution", route.resolution().wireValue()));
    attributes.add(new GraphAttribute("handoverMode", route.handoverMode().wireValue()));
    attributes.add(new GraphAttribute("shortcutMode", route.shortcutMode().wireValue()));
    attributes.add(new GraphAttribute("status", route.status().wireValue()));
    return new GraphNode(
        routeNodeId(route.name()),
        GraphNodeKind.ROUTE,
        route.name(),
        route.status() == RouteStatus.ACTIVE ? GraphState.ACTIVE : GraphState.IDLE,
        endpoint == null ? EndpointHealth.UNKNOWN : endpoint.health(),
        endpoint == null ? OptionalLong.empty() : OptionalLong.of(endpoint.generation()),
        attributes);
  }

  private static GraphNode serviceNode(
      String service,
      Route route,
      Endpoint endpoint,
      PublishedName published,
      boolean ssh,
      long now) {
    GraphState state;
    if (endpoint == null) {
      state = GraphState.IDLE;
    } else {
      state = endpoint.isExpiredAt(now) ? GraphState.EXPIRED : GraphState.ACTIVE;
    }
    List<GraphAttribute> attributes = new ArrayList<>();
    if (route != null) {
      attributes.add(new GraphAttribute("publicPath", route.publicPath()));
      attributes.add(new GraphAttribute("upstream", route.upstream()));
      attributes.add(new GraphAttribute("protocol", route.protocol().wireValue()));
    } else if (ssh) {
      attributes.add(new GraphAttribute("protocol", "ssh"));
    }
    if (published != null) {
      attributes.add(new GraphAttribute("origin", published.origin()));
      attributes.add(
          new GraphAttribute("publishedExpiresAt", Long.toString(published.expiresAt())));
    }
    if (ssh) {
      attributes.add(
          new GraphAttribute("hostKeyFingerprint", PhoneSshService.HOST_KEY_FINGERPRINT));
    }
    return new GraphNode(
        serviceNodeId(service),
        GraphNodeKind.SERVICE,
        service,
        state,
        endpoint == null ? EndpointHealth.UNKNOWN : endpoint.health(),
        endpoint == null ? OptionalLong.empty() : OptionalLong.of(endpoint.generation()),
        attributes);
  }

  private static GraphNode leaseNode(Endpoint endpoint, long now) {
    List<GraphAttribute> attributes = new ArrayList<>();
    attributes.add(new GraphAttribute("service", endpoint.service()));
    attributes.add(new GraphAttribute("gadget", endpoint.gadget()));
    attributes.add(new GraphAttribute("provider", endpoint.provider().wireValue()));
    attributes.add(new GraphAttribute("tunnelOwner", endpoint.tunnelOwner().wireValue()));
    attributes.add(new GraphAttribute("endpoint", endpoint.endpoint()));
    attributes.add(new GraphAttribute("issuedAt", Long.toString(endpoint.issuedAt())));
    attributes.add(new GraphAttribute("expiresAt", Long.toString(endpoint.expiresAt())));
    attributes.add(new GraphAttribute("leaseExpiresAt", Long.toString(endpoint.leaseExpiresAt())));
    attributes.add(
        new GraphAttribute("candidates", Integer.toString(endpoint.candidates().size())));
    endpoint.fallback().ifPresent(value -> attributes.add(new GraphAttribute("fallback", value)));
    return new GraphNode(
        leaseNodeId(endpoint),
        GraphNodeKind.LEASE,
        "generation " + endpoint.generation(),
        endpoint.isExpiredAt(now) ? GraphState.EXPIRED : GraphState.ACTIVE,
        endpoint.health(),
        OptionalLong.of(endpoint.generation()),
        attributes);
  }

  private static GraphNode providerNode(
      TunnelProvider provider, ProviderObservation observation, boolean active) {
    List<GraphAttribute> attributes = new ArrayList<>();
    if (observation != null && observation.capabilities().isPresent()) {
      TunnelCapabilities capabilities = observation.capabilities().orElseThrow();
      attributes.add(
          new GraphAttribute(
              "protocols",
              String.join(
                  ",",
                  capabilities.protocols().stream()
                      .map(protocol -> protocol.wireValue())
                      .toList())));
      attributes.add(
          new GraphAttribute(
              "authModes",
              String.join(
                  ",", capabilities.authModes().stream().map(auth -> auth.wireValue()).toList())));
      attributes.add(new GraphAttribute("quotaNotes", capabilities.quotaNotes()));
      attributes.add(
          new GraphAttribute("expiryKnown", Boolean.toString(capabilities.expiryKnown())));
      capabilities
          .lifetime()
          .ifPresent(lifetime ->
              attributes.add(
                  new GraphAttribute("lifetimeSeconds", Long.toString(lifetime.getSeconds()))));
    }
    return new GraphNode(
        providerNodeId(provider),
        GraphNodeKind.PROVIDER,
        provider.wireValue(),
        active ? GraphState.ACTIVE : GraphState.IDLE,
        observation == null ? EndpointHealth.UNKNOWN : observation.health(),
        OptionalLong.empty(),
        attributes);
  }

  private static GraphNode processNode(
      String service,
      Route route,
      ManagedService managed,
      Endpoint endpoint,
      boolean ssh,
      long now) {
    String upstream = upstreamLabel(route, managed, ssh);
    List<GraphAttribute> attributes = new ArrayList<>();
    attributes.add(new GraphAttribute("service", service));
    attributes.add(new GraphAttribute("managed", Boolean.toString(managed != null)));
    if (managed != null) {
      attributes.add(new GraphAttribute("localPort", Integer.toString(managed.localPort())));
    }
    if (ssh) {
      attributes.add(new GraphAttribute("address", PhoneSshService.ORIGIN));
      attributes.add(
          new GraphAttribute("hostKeyFingerprint", PhoneSshService.HOST_KEY_FINGERPRINT));
    }
    boolean live = endpoint != null && !endpoint.isExpiredAt(now);
    return new GraphNode(
        processNodeId(service),
        GraphNodeKind.PROCESS,
        ssh ? PhoneSshService.PROCESS_LABEL : upstream,
        live ? GraphState.ACTIVE : GraphState.IDLE,
        endpoint == null ? EndpointHealth.UNKNOWN : endpoint.health(),
        endpoint == null ? OptionalLong.empty() : OptionalLong.of(endpoint.generation()),
        attributes);
  }

  private static void addAgentConnections(
      List<GraphConnection> connections, Map<String, GadgetPresence> presence) {
    for (GadgetPresence link : presence.values()) {
      List<GraphAttribute> attributes = new ArrayList<>();
      link.lastSeenAt()
          .ifPresent(lastSeen ->
              attributes.add(new GraphAttribute("lastSeenAt", Long.toString(lastSeen))));
      connections.add(
          new GraphConnection(
              "conn:agent:" + link.gadget(),
              GraphConnectionKind.AGENT,
              "agent control",
              gadgetNodeId(link.gadget()),
              DEVICE_ID,
              "wss",
              GraphDirection.BIDIRECTIONAL,
              link.connected() ? GraphState.CONNECTED : GraphState.DISCONNECTED,
              EndpointHealth.UNKNOWN,
              OptionalLong.empty(),
              attributes,
              Optional.empty()));
    }
  }

  private static void addResolveConnections(
      List<GraphConnection> connections,
      TreeSet<String> services,
      Map<String, Route> routes,
      Map<String, Endpoint> endpoints,
      TreeSet<String> sshServices,
      long now) {
    for (String service : services) {
      Endpoint endpoint = endpoints.get(service);
      List<GraphAttribute> attributes = new ArrayList<>();
      attributes.add(new GraphAttribute("path", "/_resolve/" + service));
      Route route = routes.get(service);
      if (route != null) {
        attributes.add(new GraphAttribute("publicPath", route.publicPath()));
      }
      connections.add(
          new GraphConnection(
              "conn:resolve:" + service,
              GraphConnectionKind.RESOLVE,
              "lookup",
              DEVICE_ID,
              serviceNodeId(service),
              sshServices.contains(service) ? "ssh" : "http",
              GraphDirection.FORWARD,
              endpointState(endpoint, now),
              endpoint == null ? EndpointHealth.UNKNOWN : endpoint.health(),
              endpoint == null ? OptionalLong.empty() : OptionalLong.of(endpoint.generation()),
              attributes,
              Optional.empty()));
    }
  }

  private static void addRouteConnections(
      List<GraphConnection> connections,
      Collection<Route> routes,
      Map<String, Endpoint> endpoints) {
    for (Route route : routes) {
      Endpoint endpoint = endpoints.get(route.name());
      connections.add(
          new GraphConnection(
              "conn:route:" + route.name(),
              GraphConnectionKind.ROUTE,
              "public route",
              routeNodeId(route.name()),
              serviceNodeId(route.name()),
              route.protocol().wireValue(),
              GraphDirection.FORWARD,
              route.status() == RouteStatus.ACTIVE ? GraphState.ACTIVE : GraphState.IDLE,
              endpoint == null ? EndpointHealth.UNKNOWN : endpoint.health(),
              endpoint == null ? OptionalLong.empty() : OptionalLong.of(endpoint.generation()),
              List.of(
                  new GraphAttribute("publicPath", route.publicPath()),
                  new GraphAttribute("auth", route.auth().wireValue())),
              Optional.empty()));
    }
  }

  private static void addEndpointConnections(
      List<GraphConnection> connections,
      Collection<Endpoint> endpoints,
      Optional<GraphQuota> ngrokQuota,
      long now) {
    for (Endpoint endpoint : endpoints) {
      GraphState state = endpointState(endpoint, now);
      String protocol = protocolForAddress(endpoint.endpoint());
      connections.add(
          new GraphConnection(
              "conn:lease:" + endpoint.service(),
              GraphConnectionKind.LEASE,
              "current endpoint lease",
              serviceNodeId(endpoint.service()),
              leaseNodeId(endpoint),
              protocol,
              GraphDirection.FORWARD,
              state,
              endpoint.health(),
              OptionalLong.of(endpoint.generation()),
              List.of(
                  new GraphAttribute("endpoint", endpoint.endpoint()),
                  new GraphAttribute("expiresAt", Long.toString(endpoint.expiresAt())),
                  new GraphAttribute("leaseExpiresAt", Long.toString(endpoint.leaseExpiresAt()))),
              Optional.empty()));
      if (endpoint.provider() == TunnelProvider.AUTO) {
        continue;
      }
      Optional<GraphQuota> quota =
          endpoint.provider() == TunnelProvider.NGROK_DIRECT ? ngrokQuota : Optional.empty();
      connections.add(
          new GraphConnection(
              "conn:tunnel:" + endpoint.service() + ":" + endpoint.generation(),
              GraphConnectionKind.TUNNEL,
              "tunnel endpoint",
              leaseNodeId(endpoint),
              providerNodeId(endpoint.provider()),
              protocol,
              GraphDirection.FORWARD,
              state,
              endpoint.health(),
              OptionalLong.of(endpoint.generation()),
              List.of(
                  new GraphAttribute("endpoint", endpoint.endpoint()),
                  new GraphAttribute("tunnelOwner", endpoint.tunnelOwner().wireValue())),
              quota));
    }
  }

  private static void addUpstreamConnections(
      List<GraphConnection> connections,
      TreeSet<String> processServices,
      Map<String, Route> routes,
      Map<String, ManagedService> managed,
      Map<String, Endpoint> endpoints,
      TreeSet<String> sshServices,
      long now) {
    for (String service : processServices) {
      Endpoint endpoint = endpoints.get(service);
      Route route = routes.get(service);
      boolean ssh = sshServices.contains(service);
      String upstream = upstreamLabel(route, managed.get(service), ssh);
      List<GraphAttribute> attributes = new ArrayList<>();
      attributes.add(new GraphAttribute("upstream", upstream));
      if (ssh) {
        attributes.add(
            new GraphAttribute("hostKeyFingerprint", PhoneSshService.HOST_KEY_FINGERPRINT));
      }
      connections.add(
          new GraphConnection(
              "conn:upstream:" + service,
              GraphConnectionKind.UPSTREAM,
              "upstream",
              serviceNodeId(service),
              processNodeId(service),
              ssh ? "ssh" : upstreamProtocol(route),
              GraphDirection.FORWARD,
              endpoint != null && !endpoint.isExpiredAt(now) ? GraphState.ACTIVE : GraphState.IDLE,
              endpoint == null ? EndpointHealth.UNKNOWN : endpoint.health(),
              endpoint == null ? OptionalLong.empty() : OptionalLong.of(endpoint.generation()),
              attributes,
              Optional.empty()));
    }
  }

  private static String upstreamLabel(Route route, ManagedService managed, boolean ssh) {
    if (route != null) {
      return route.upstream();
    }
    if (ssh) {
      return PhoneSshService.ORIGIN;
    }
    return "127.0.0.1:" + managed.localPort();
  }

  private static void addPublishConnections(
      List<GraphConnection> connections, Collection<PublishedName> publishedNames, long now) {
    for (PublishedName published : publishedNames) {
      connections.add(
          new GraphConnection(
              "conn:publish:" + published.name(),
              GraphConnectionKind.PUBLISH,
              "published name",
              gadgetNodeId(published.gadget()),
              serviceNodeId(published.name()),
              "http",
              GraphDirection.FORWARD,
              published.expiresAt() > now ? GraphState.ACTIVE : GraphState.EXPIRED,
              EndpointHealth.UNKNOWN,
              OptionalLong.of(published.generation()),
              List.of(
                  new GraphAttribute("origin", published.origin()),
                  new GraphAttribute("expiresAt", Long.toString(published.expiresAt()))),
              Optional.empty()));
    }
  }

  private static String upstreamProtocol(Route route) {
    if (route == null) {
      return "http";
    }
    Protocol protocol = route.protocol();
    switch (protocol) {
      case WEBSITE:
      case HTTP_API:
        return "http";
      case WEBSOCKET:
        return "ws";
      case SSH:
        return "ssh";
      case TCP:
        return "tcp";
      default:
        return UNKNOWN_PROTOCOL;
    }
  }

  private static GraphState endpointState(Endpoint endpoint, long now) {
    if (endpoint == null) {
      return GraphState.IDLE;
    }
    return endpoint.isExpiredAt(now) ? GraphState.EXPIRED : GraphState.ACTIVE;
  }

  private static String protocolForAddress(String address) {
    String lower = address.toLowerCase(Locale.ROOT);
    if (lower.startsWith("https://")) {
      return "https";
    }
    if (lower.startsWith("http://")) {
      return "http";
    }
    if (lower.startsWith("wss://")) {
      return "wss";
    }
    if (lower.startsWith("ws://")) {
      return "ws";
    }
    int separator = lower.indexOf("://");
    if (separator > 0) {
      return lower.substring(0, separator);
    }
    return lower.contains(":") ? "tcp" : UNKNOWN_PROTOCOL;
  }

  private static boolean ownsLive(
      String gadget,
      Map<String, Endpoint> endpoints,
      Map<String, PublishedName> published,
      long now) {
    for (Endpoint endpoint : endpoints.values()) {
      if (endpoint.gadget().equals(gadget) && !endpoint.isExpiredAt(now)) {
        return true;
      }
    }
    for (PublishedName name : published.values()) {
      if (name.gadget().equals(gadget) && name.expiresAt() > now) {
        return true;
      }
    }
    return false;
  }

  private static boolean anyLiveEndpoint(
      TunnelProvider provider, Map<String, Endpoint> endpoints, long now) {
    for (Endpoint endpoint : endpoints.values()) {
      if (endpoint.provider() == provider && !endpoint.isExpiredAt(now)) {
        return true;
      }
    }
    return false;
  }

  private static TreeSet<String> serviceNames(
      Map<String, Route> routes,
      Map<String, Endpoint> endpoints,
      Map<String, PublishedName> published,
      Map<String, ManagedService> managed) {
    TreeSet<String> names = new TreeSet<>();
    names.addAll(routes.keySet());
    names.addAll(endpoints.keySet());
    names.addAll(published.keySet());
    names.addAll(managed.keySet());
    return names;
  }

  private static TreeSet<String> gadgetNames(
      Map<String, Gadget> gadgets,
      Map<String, Endpoint> endpoints,
      Map<String, PublishedName> published,
      Map<String, GadgetPresence> presence) {
    TreeSet<String> names = new TreeSet<>();
    names.addAll(gadgets.keySet());
    names.addAll(presence.keySet());
    for (Endpoint endpoint : endpoints.values()) {
      names.add(endpoint.gadget());
    }
    for (PublishedName name : published.values()) {
      names.add(name.gadget());
    }
    return names;
  }

  private static TreeSet<String> phoneSshServices(
      TreeSet<String> services, Map<String, Route> routes, Map<String, PublishedName> published) {
    TreeSet<String> names = new TreeSet<>();
    for (String service : services) {
      if (isPhoneSshService(service, routes.get(service), published.get(service))) {
        names.add(service);
      }
    }
    return names;
  }

  private static boolean isPhoneSshService(String service, Route route, PublishedName published) {
    if (!PhoneSshService.isDirectoryName(service)) {
      return false;
    }
    if (published != null && PhoneSshService.isPublished(published)) {
      return true;
    }
    return route != null && PhoneSshService.ORIGIN.equals(route.upstream());
  }

  private static TreeSet<String> processServices(
      Map<String, Route> routes, Map<String, ManagedService> managed, TreeSet<String> sshServices) {
    TreeSet<String> services = new TreeSet<>();
    services.addAll(routes.keySet());
    services.addAll(managed.keySet());
    services.addAll(sshServices);
    return services;
  }

  private static Map<String, Route> routesByName(List<Route> routes) {
    TreeMap<String, Route> byName = new TreeMap<>();
    for (Route route : routes) {
      putOnce(byName, route.name(), route, "route");
    }
    return byName;
  }

  private static Map<String, Endpoint> endpointsByService(List<Endpoint> endpoints) {
    TreeMap<String, Endpoint> byService = new TreeMap<>();
    for (Endpoint endpoint : endpoints) {
      putOnce(byService, endpoint.service(), endpoint, "endpoint");
    }
    return byService;
  }

  private static Map<String, PublishedName> publishedByName(List<PublishedName> published) {
    TreeMap<String, PublishedName> byName = new TreeMap<>();
    for (PublishedName name : published) {
      putOnce(byName, name.name(), name, "published name");
    }
    return byName;
  }

  private static Map<String, ManagedService> managedByService(List<ManagedService> managed) {
    TreeMap<String, ManagedService> byService = new TreeMap<>();
    for (ManagedService service : managed) {
      putOnce(byService, service.service(), service, "managed service");
    }
    return byService;
  }

  private static Map<String, Gadget> gadgetsByName(List<Gadget> gadgets) {
    TreeMap<String, Gadget> byName = new TreeMap<>();
    for (Gadget gadget : gadgets) {
      putOnce(byName, gadget.name(), gadget, "gadget");
    }
    return byName;
  }

  private static Map<String, ProviderObservation> observationsByProvider(
      List<ProviderObservation> observations) {
    TreeMap<String, ProviderObservation> byProvider = new TreeMap<>();
    for (ProviderObservation observation : observations) {
      putOnce(byProvider, observation.provider().wireValue(), observation, "provider");
    }
    return byProvider;
  }

  private static Map<String, GadgetPresence> presenceByGadget(List<GadgetPresence> presence) {
    TreeMap<String, GadgetPresence> byGadget = new TreeMap<>();
    for (GadgetPresence link : presence) {
      putOnce(byGadget, link.gadget(), link, "presence gadget");
    }
    return byGadget;
  }

  private static Map<String, TunnelProvider> referencedProviders(
      Map<String, Route> routes, Map<String, Endpoint> endpoints) {
    TreeMap<String, TunnelProvider> providers = new TreeMap<>();
    for (Route route : routes.values()) {
      if (route.tunnelProvider() != TunnelProvider.AUTO) {
        providers.put(route.tunnelProvider().wireValue(), route.tunnelProvider());
      }
    }
    for (Endpoint endpoint : endpoints.values()) {
      if (endpoint.provider() != TunnelProvider.AUTO) {
        providers.put(endpoint.provider().wireValue(), endpoint.provider());
      }
    }
    return providers;
  }

  private static <T> void putOnce(Map<String, T> map, String key, T value, String kind) {
    if (map.put(key, value) != null) {
      throw new IllegalArgumentException("duplicate " + kind + ": " + key);
    }
  }

  private static String gadgetNodeId(String gadget) {
    return "gadget:" + gadget;
  }

  private static String routeNodeId(String route) {
    return "route:" + route;
  }

  private static String serviceNodeId(String service) {
    return "service:" + service;
  }

  private static String leaseNodeId(Endpoint endpoint) {
    return "lease:" + endpoint.service() + ":" + endpoint.generation();
  }

  private static String providerNodeId(TunnelProvider provider) {
    return "provider:" + provider.wireValue();
  }

  private static String processNodeId(String service) {
    return "process:" + service;
  }
}
