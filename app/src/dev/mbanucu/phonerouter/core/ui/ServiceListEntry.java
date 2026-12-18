package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import java.util.Objects;
import java.util.Optional;

/** One configured directory service paired with its current endpoint, if any. */
public record ServiceListEntry(
    String name, Optional<Endpoint> endpoint, ShortcutMode shortcutMode) {
  public ServiceListEntry {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    endpoint = Objects.requireNonNull(endpoint, "endpoint");
    shortcutMode = Objects.requireNonNull(shortcutMode, "shortcutMode");
  }
}
