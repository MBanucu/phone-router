package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;

/** Rendered provider detail: overview, quota/usage, serving routes, health history and config. */
public record ProviderDetailView(
    String provider,
    String title,
    ProviderPoolState state,
    String subtitle,
    String degradedNotice,
    int quotaPermille,
    boolean hasQuotaMeter,
    List<ProviderInfoRow> overview,
    List<ProviderInfoRow> quotaUsage,
    List<ProviderRouteView> serving,
    List<ProviderHealthEvent> healthHistory,
    List<ProviderInfoRow> healthSelection,
    List<ProviderRouteView> configuredRoutes,
    List<ProviderInfoRow> configuration,
    String lastHostname,
    List<String> relatedServices) {
  public ProviderDetailView {
    if (provider == null || provider.isBlank()) {
      throw new IllegalArgumentException("provider must not be blank");
    }
    if (title == null || title.isBlank()) {
      throw new IllegalArgumentException("title must not be blank");
    }
    Objects.requireNonNull(state, "state");
    Objects.requireNonNull(subtitle, "subtitle");
    Objects.requireNonNull(degradedNotice, "degradedNotice");
    if (quotaPermille < 0 || quotaPermille > 10_000) {
      throw new IllegalArgumentException("quotaPermille must be 0..10000: " + quotaPermille);
    }
    overview = List.copyOf(Objects.requireNonNull(overview, "overview"));
    quotaUsage = List.copyOf(Objects.requireNonNull(quotaUsage, "quotaUsage"));
    serving = List.copyOf(Objects.requireNonNull(serving, "serving"));
    healthHistory = List.copyOf(Objects.requireNonNull(healthHistory, "healthHistory"));
    healthSelection = List.copyOf(Objects.requireNonNull(healthSelection, "healthSelection"));
    configuredRoutes = List.copyOf(Objects.requireNonNull(configuredRoutes, "configuredRoutes"));
    configuration = List.copyOf(Objects.requireNonNull(configuration, "configuration"));
    Objects.requireNonNull(lastHostname, "lastHostname");
    relatedServices = List.copyOf(Objects.requireNonNull(relatedServices, "relatedServices"));
  }
}
