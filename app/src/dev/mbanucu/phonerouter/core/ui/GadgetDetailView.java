package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;

/** Rendered gadget detail: connection/token info, owned routes and endpoint summary. */
public record GadgetDetailView(
    String name,
    GadgetConnectionState state,
    String subtitle,
    String session,
    String snapshot,
    String tokenId,
    String tokenCreated,
    String defaultProvider,
    List<GadgetRouteView> routes,
    String currentEndpoint,
    String generation,
    String expiry,
    String health) {
  public GadgetDetailView {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    Objects.requireNonNull(state, "state");
    Objects.requireNonNull(subtitle, "subtitle");
    Objects.requireNonNull(session, "session");
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(tokenId, "tokenId");
    Objects.requireNonNull(tokenCreated, "tokenCreated");
    Objects.requireNonNull(defaultProvider, "defaultProvider");
    routes = List.copyOf(Objects.requireNonNull(routes, "routes"));
    Objects.requireNonNull(currentEndpoint, "currentEndpoint");
    Objects.requireNonNull(generation, "generation");
    Objects.requireNonNull(expiry, "expiry");
    Objects.requireNonNull(health, "health");
  }
}
