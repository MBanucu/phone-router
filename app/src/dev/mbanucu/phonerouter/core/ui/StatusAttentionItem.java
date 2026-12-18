package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;
import java.util.Optional;

/** One Needs attention line with an optional route target for navigation. */
public record StatusAttentionItem(Optional<String> routeName, String text) {
  public StatusAttentionItem {
    Objects.requireNonNull(routeName, "routeName");
    if (routeName.isPresent() && routeName.get().isBlank()) {
      throw new IllegalArgumentException("routeName must not be blank");
    }
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException("text must not be blank");
    }
  }

  public boolean targetsRoute() {
    return routeName.isPresent();
  }
}
