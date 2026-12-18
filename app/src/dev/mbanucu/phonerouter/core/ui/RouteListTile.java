package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One clickable route list tile: name, health tag and stable-name-to-endpoint summary. */
public record RouteListTile(String name, RouteHealthState health, String summary) {
  public RouteListTile {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    Objects.requireNonNull(health, "health");
    Objects.requireNonNull(summary, "summary");
  }
}
