package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One route summary listed on a provider detail page. */
public record ProviderRouteView(String name, String summary) {
  public ProviderRouteView {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    Objects.requireNonNull(summary, "summary");
  }
}
