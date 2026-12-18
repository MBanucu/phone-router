package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import java.util.Objects;
import java.util.Optional;

/**
 * One directory route/service paired with its current endpoint and optional route configuration.
 */
public record ServiceListEntry(
    String name, Optional<Endpoint> endpoint, ShortcutMode shortcutMode, Optional<Route> route) {
  public ServiceListEntry {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    endpoint = Objects.requireNonNull(endpoint, "endpoint");
    shortcutMode = Objects.requireNonNull(shortcutMode, "shortcutMode");
    route = Objects.requireNonNull(route, "route");
    if (route.isPresent() && !route.get().name().equals(name)) {
      throw new IllegalArgumentException("route name must match entry name: " + name);
    }
  }

  public ServiceListEntry(String name, Optional<Endpoint> endpoint, ShortcutMode shortcutMode) {
    this(name, endpoint, shortcutMode, Optional.empty());
  }
}
