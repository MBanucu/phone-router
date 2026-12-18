package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/** Reads routes and current endpoints into one immutable service list snapshot. */
public final class ServiceCatalog {
  private final SqliteRouteDao routes;
  private final SqliteEndpointDao endpoints;

  public ServiceCatalog(SqliteRouteDao routes, SqliteEndpointDao endpoints) {
    this.routes = Objects.requireNonNull(routes, "routes");
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
  }

  public ServiceListSnapshot snapshot() {
    Map<String, Route> routesByName = routesByName();
    Map<String, Endpoint> endpointsByService = endpointsByService();
    TreeSet<String> names = new TreeSet<>();
    names.addAll(routesByName.keySet());
    names.addAll(endpointsByService.keySet());
    List<ServiceListEntry> entries = new ArrayList<>();
    for (String name : names) {
      Optional<Route> route = Optional.ofNullable(routesByName.get(name));
      ShortcutMode mode = route.map(Route::shortcutMode).orElse(ShortcutMode.AUTO);
      entries.add(
          new ServiceListEntry(
              name, Optional.ofNullable(endpointsByService.get(name)), mode, route));
    }
    return new ServiceListSnapshot(entries);
  }

  private Map<String, Route> routesByName() {
    Map<String, Route> byName = new HashMap<>();
    for (Route route : routes.findAll()) {
      byName.put(route.name(), route);
    }
    return byName;
  }

  private Map<String, Endpoint> endpointsByService() {
    Map<String, Endpoint> byService = new HashMap<>();
    for (Endpoint endpoint : endpoints.findAll()) {
      byService.put(endpoint.service(), endpoint);
    }
    return byService;
  }
}
