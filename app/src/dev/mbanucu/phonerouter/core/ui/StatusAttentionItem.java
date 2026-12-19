package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;
import java.util.Optional;

/**
 * One Status attention problem rendered as its own tile with an optional route, provider or screen
 * destination.
 */
public record StatusAttentionItem(
    Optional<String> routeName,
    Optional<String> providerName,
    StatusAttentionTarget target,
    String title,
    String detail) {

  public StatusAttentionItem(
      Optional<String> routeName, Optional<String> providerName, String title, String detail) {
    this(routeName, providerName, defaultTarget(routeName, providerName), title, detail);
  }

  public StatusAttentionItem {
    Objects.requireNonNull(routeName, "routeName");
    Objects.requireNonNull(providerName, "providerName");
    Objects.requireNonNull(target, "target");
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
    if (target == StatusAttentionTarget.ROUTE && routeName.isEmpty()) {
      throw new IllegalArgumentException("route target requires a route name");
    }
    if (target == StatusAttentionTarget.PROVIDER && providerName.isEmpty()) {
      throw new IllegalArgumentException("provider target requires a provider name");
    }
    if (routeName.isPresent() && target != StatusAttentionTarget.ROUTE) {
      throw new IllegalArgumentException("route name requires the route target");
    }
    if (providerName.isPresent() && target != StatusAttentionTarget.PROVIDER) {
      throw new IllegalArgumentException("provider name requires the provider target");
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

  private static StatusAttentionTarget defaultTarget(
      Optional<String> routeName, Optional<String> providerName) {
    if (routeName != null && routeName.isPresent()) {
      return StatusAttentionTarget.ROUTE;
    }
    if (providerName != null && providerName.isPresent()) {
      return StatusAttentionTarget.PROVIDER;
    }
    return StatusAttentionTarget.SETTINGS;
  }
}
