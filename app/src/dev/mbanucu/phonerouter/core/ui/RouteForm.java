package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Route;
import java.util.Objects;

/** Raw editable route fields as wire strings; validation happens at the boundary. */
public record RouteForm(
    String name,
    String provider,
    String protocol,
    String publicPath,
    String upstream,
    String auth,
    String status,
    String tunnelProvider,
    String resolution,
    String tunnelOwner,
    String updateMode,
    String handoverMode,
    String shortcutMode,
    String notes) {

  public static RouteForm blank() {
    return new RouteForm("", "", "", "", "", "", "", "", "", "", "", "", "", "");
  }

  public static RouteForm fromRoute(Route route) {
    Objects.requireNonNull(route, "route");
    return new RouteForm(
        route.name(),
        route.provider().wireValue(),
        route.protocol().wireValue(),
        route.publicPath(),
        route.upstream(),
        route.auth().wireValue(),
        route.status().wireValue(),
        route.tunnelProvider().wireValue(),
        route.resolution().wireValue(),
        route.tunnelOwner().wireValue(),
        route.updateMode().wireValue(),
        route.handoverMode().wireValue(),
        route.shortcutMode().wireValue(),
        route.notes());
  }
}
