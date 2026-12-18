package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One clickable Settings section tile with a short live summary for its subpage. */
public record SettingsListTile(SettingsNavigation.Page page, String summary) {
  public SettingsListTile {
    Objects.requireNonNull(page, "page");
    Objects.requireNonNull(summary, "summary");
    if (summary.isBlank()) {
      throw new IllegalArgumentException("summary must not be blank");
    }
  }
}
