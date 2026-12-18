package dev.mbanucu.phonerouter.core;

import java.util.Objects;

/** Outcome of rotating one route's endpoint immediately through its owner path. */
public record RouteRotation(String route, boolean managedRotated, boolean agentOrdered) {
  public RouteRotation {
    String name = Objects.requireNonNull(route, "route").strip();
    if (name.isEmpty()) {
      throw new IllegalArgumentException("route must not be blank");
    }
    route = name;
    if (managedRotated == agentOrdered) {
      throw new IllegalArgumentException("rotation must be either managed or agent-ordered");
    }
  }

  public String describe() {
    return (managedRotated ? "Rotated endpoint for " : "Ordered rotate-now for ") + route;
  }
}
