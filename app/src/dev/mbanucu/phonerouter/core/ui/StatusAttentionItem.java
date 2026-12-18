package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;
import java.util.Optional;

/**
 * One Status attention problem rendered as its own tile with an optional route or provider target.
 */
public record StatusAttentionItem(
    Optional<String> routeName, Optional<String> providerName, String title, String detail) {
  public StatusAttentionItem {
    Objects.requireNonNull(routeName, "routeName");
    Objects.requireNonNull(providerName, "providerName");
    if (routeName.isPresent() && routeName.get().isBlank()) {
      throw new IllegalArgumentException("routeName must not be blank");
    }
    if (providerName.isPresent() && providerName.get().isBlank()) {
      throw new IllegalArgumentException("providerName must not be blank");
    }
    if (routeName.isPresent() && providerName.isPresent()) {
      throw new IllegalArgumentException(
          "attention item cannot target both a route and a provider");
    }
    if (title == null || title.isBlank()) {
      throw new IllegalArgumentException("title must not be blank");
    }
    detail = Objects.requireNonNull(detail, "detail");
  }

  public boolean targetsRoute() {
    return routeName.isPresent();
  }

  public boolean targetsProvider() {
    return providerName.isPresent();
  }

  public String text() {
    return detail.isBlank() ? title : title + " \u00b7 " + detail;
  }
}
