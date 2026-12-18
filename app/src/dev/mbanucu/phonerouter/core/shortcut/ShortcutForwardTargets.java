package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.TunnelSupervisor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Builds forwarder targets from running phone-managed services and active routes whose upstream is
 * loopback. Routes with shortcutMode never or a non-active status are denied.
 */
public final class ShortcutForwardTargets implements ForwardTargetSource {
  private final SqliteEndpointDao endpoints;
  private final SqliteRouteDao routes;
  private final TunnelSupervisor supervisor;

  public ShortcutForwardTargets(
      SqliteEndpointDao endpoints, SqliteRouteDao routes, TunnelSupervisor supervisor) {
    if (endpoints == null) {
      throw new IllegalArgumentException("endpoints must not be null");
    }
    if (routes == null) {
      throw new IllegalArgumentException("routes must not be null");
    }
    if (supervisor == null) {
      throw new IllegalArgumentException("supervisor must not be null");
    }
    this.endpoints = endpoints;
    this.routes = routes;
    this.supervisor = supervisor;
  }

  @Override
  public List<ForwardTarget> current() {
    Map<String, ForwardTarget> targets = new LinkedHashMap<>();
    for (ManagedService managed : supervisor.activeServices()) {
      Optional<Route> route = routes.findByName(managed.service());
      if (route.isPresent() && !shortcutAllowed(route.get())) {
        continue;
      }
      targets.put(
          managed.service(),
          new ForwardTarget(managed.service(), LoopbackUpstream.localhost(managed.localPort())));
    }
    for (Route route : routes.findAll()) {
      routeTarget(route).ifPresent(target -> targets.putIfAbsent(target.service(), target));
    }
    for (Endpoint endpoint : endpoints.findAll()) {
      if (targets.containsKey(endpoint.service())) {
        continue;
      }
      routeTarget(endpoint.service()).ifPresent(target -> targets.put(target.service(), target));
    }
    return List.copyOf(targets.values());
  }

  private Optional<ForwardTarget> routeTarget(String service) {
    return routes.findByName(service).flatMap(ShortcutForwardTargets::routeTarget);
  }

  private static Optional<ForwardTarget> routeTarget(Route route) {
    if (!shortcutAllowed(route)) {
      return Optional.empty();
    }
    return LoopbackUpstream.parse(route.upstream())
        .map(upstream -> new ForwardTarget(route.name(), upstream));
  }

  private static boolean shortcutAllowed(Route route) {
    return route.status() == RouteStatus.ACTIVE && route.shortcutMode().allowsLocalExposure();
  }
}
