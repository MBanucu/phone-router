package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;

/** Rendered route detail: current endpoint, health, expiry, provider and ranked candidates. */
public record RouteDetailView(
    String name,
    String subtitle,
    boolean configured,
    RouteHealthState health,
    String endpoint,
    String generation,
    String provider,
    String upstream,
    String expiry,
    List<RouteCandidateView> candidates) {
  public RouteDetailView {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    Objects.requireNonNull(subtitle, "subtitle");
    Objects.requireNonNull(health, "health");
    Objects.requireNonNull(endpoint, "endpoint");
    Objects.requireNonNull(generation, "generation");
    Objects.requireNonNull(provider, "provider");
    Objects.requireNonNull(upstream, "upstream");
    Objects.requireNonNull(expiry, "expiry");
    candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
  }
}
