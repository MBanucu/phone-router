package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One clickable gadget list tile: name, connection state and provider/token/last-seen summary. */
public record GadgetListTile(String name, GadgetConnectionState state, String summary) {
  public GadgetListTile {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    Objects.requireNonNull(state, "state");
    Objects.requireNonNull(summary, "summary");
  }
}
