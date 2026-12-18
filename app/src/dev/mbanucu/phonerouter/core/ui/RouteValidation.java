package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Route;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Outcome of validating a route form: exactly one of a route or error list is present. */
public record RouteValidation(Optional<Route> route, List<String> errors) {
  public RouteValidation {
    Objects.requireNonNull(route, "route");
    errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
    if (route.isPresent() != errors.isEmpty()) {
      throw new IllegalArgumentException("route and errors must be mutually exclusive");
    }
  }

  public static RouteValidation valid(Route route) {
    return new RouteValidation(Optional.of(Objects.requireNonNull(route, "route")), List.of());
  }

  public static RouteValidation invalid(List<String> errors) {
    Objects.requireNonNull(errors, "errors");
    if (errors.isEmpty()) {
      throw new IllegalArgumentException("errors must not be empty when invalid");
    }
    return new RouteValidation(Optional.empty(), errors);
  }

  public boolean valid() {
    return route.isPresent();
  }
}
