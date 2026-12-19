package dev.mbanucu.phonerouter.core.registry;

import java.util.Objects;
import java.util.Optional;

/** Shared route name and public-path conflict checks used by UI, HTTP admin and shell callers. */
public final class RouteConflicts {
  private RouteConflicts() {}

  /** Returns the create conflict for a new route, or empty when it can be inserted. */
  public static Optional<String> createConflict(SqliteRouteDao routes, Route route) {
    Objects.requireNonNull(routes, "routes");
    Objects.requireNonNull(route, "route");
    if (routes.findByName(route.name()).isPresent()) {
      return Optional.of("route already exists: " + route.name());
    }
    return publicPathConflict(routes, route);
  }

  /** Returns the public-path ownership conflict for a route, or empty when its path is free. */
  public static Optional<String> publicPathConflict(SqliteRouteDao routes, Route route) {
    Objects.requireNonNull(routes, "routes");
    Objects.requireNonNull(route, "route");
    Optional<Route> owner = routes.findByPublicPath(route.publicPath());
    if (owner.isPresent() && !owner.get().name().equals(route.name())) {
      return Optional.of("publicPath already in use: " + route.publicPath());
    }
    return Optional.empty();
  }
}
