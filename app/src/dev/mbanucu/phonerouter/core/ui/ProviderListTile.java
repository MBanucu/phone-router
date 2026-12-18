package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One clickable provider list tile: name, pool state, capability summary and quota usage. */
public record ProviderListTile(
    String provider,
    String title,
    ProviderPoolState state,
    String role,
    String summary,
    String usage,
    int quotaPermille,
    boolean hasQuotaMeter) {
  public ProviderListTile {
    if (provider == null || provider.isBlank()) {
      throw new IllegalArgumentException("provider must not be blank");
    }
    if (title == null || title.isBlank()) {
      throw new IllegalArgumentException("title must not be blank");
    }
    Objects.requireNonNull(state, "state");
    if (role == null || role.isBlank()) {
      throw new IllegalArgumentException("role must not be blank");
    }
    Objects.requireNonNull(summary, "summary");
    Objects.requireNonNull(usage, "usage");
    if (quotaPermille < 0 || quotaPermille > 10_000) {
      throw new IllegalArgumentException("quotaPermille must be 0..10000: " + quotaPermille);
    }
  }
}
