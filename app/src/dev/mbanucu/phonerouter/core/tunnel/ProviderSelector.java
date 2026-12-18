package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Arbitrates tunnel provider selection for a service: filters the ordered candidates by
 * capabilities, health and quota, picks the first viable provider, keeps the viable order for
 * failover, and records the decision in the audit log.
 */
public final class ProviderSelector {
  private static final String ACTOR = "phone";

  private final TunnelProviderRegistry registry;
  private final ProviderQuota quota;
  private final SqliteAuditDao auditLog;

  public ProviderSelector(
      TunnelProviderRegistry registry, ProviderQuota quota, SqliteAuditDao auditLog) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.quota = Objects.requireNonNull(quota, "quota");
    this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
  }

  public ProviderSelection select(String service, ProviderStrategy strategy, long now) {
    return select(service, strategy, now, Set.of());
  }

  /** Selects among candidates, skipping every provider in {@code excluded} as failed. */
  public ProviderSelection select(
      String service, ProviderStrategy strategy, long now, Set<TunnelProvider> excluded) {
    requireText(service, "service");
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
    if (excluded == null) {
      throw new IllegalArgumentException("excluded must not be null");
    }
    List<TunnelProvider> viable = new ArrayList<>();
    List<String> skipped = new ArrayList<>();
    for (TunnelProvider provider : candidates(strategy)) {
      Optional<String> rejection = rejection(provider, strategy.constraints(), excluded);
      if (rejection.isPresent()) {
        skipped.add(provider.wireValue() + " (" + rejection.get() + ")");
      } else {
        viable.add(provider);
      }
    }
    ProviderSelection selection = new ProviderSelection(viable, reason(viable, skipped));
    recordDecision(service, now, selection);
    return selection;
  }

  private List<TunnelProvider> candidates(ProviderStrategy strategy) {
    if (!strategy.isAuto()) {
      return strategy.preferences();
    }
    return registry.providerIds();
  }

  private Optional<String> rejection(
      TunnelProvider provider, ProviderConstraints constraints, Set<TunnelProvider> excluded) {
    if (excluded.contains(provider)) {
      return Optional.of("failed");
    }
    Optional<TunnelProviderPlugin> registered = registry.find(provider);
    if (registered.isEmpty()) {
      return Optional.of("not registered");
    }
    Optional<TunnelProviderPlugin> variant = registry.find(provider, constraints.protocol());
    if (variant.isEmpty()) {
      return Optional.of("protocol " + constraints.protocol().wireValue() + " unsupported");
    }
    TunnelProviderPlugin plugin = variant.get();
    Optional<String> capabilityMismatch = capabilityMismatch(plugin.capabilities(), constraints);
    if (capabilityMismatch.isPresent()) {
      return capabilityMismatch;
    }
    if (registry.health(provider, constraints.protocol()) == EndpointHealth.UNHEALTHY) {
      return Optional.of("unhealthy");
    }
    if (!quota.available(provider)) {
      return Optional.of("quota exhausted");
    }
    return Optional.empty();
  }

  private static Optional<String> capabilityMismatch(
      TunnelCapabilities capabilities, ProviderConstraints constraints) {
    if (!capabilities.supportsProtocol(constraints.protocol())) {
      return Optional.of("protocol " + constraints.protocol().wireValue() + " unsupported");
    }
    Optional<Duration> required = constraints.requiredLifetime();
    if (required.isPresent()
        && capabilities.lifetime().isPresent()
        && capabilities.lifetime().get().compareTo(required.get()) < 0) {
      return Optional.of("lifetime shorter than " + required.get());
    }
    if (constraints.noInterstitial() && capabilities.interstitial()) {
      return Optional.of("browser interstitial");
    }
    return Optional.empty();
  }

  private static String reason(List<TunnelProvider> viable, List<String> skipped) {
    String decision =
        viable.isEmpty() ? "no viable provider" : "selected " + viable.get(0).wireValue();
    if (skipped.isEmpty()) {
      return decision;
    }
    return decision + "; skipped " + String.join(", ", skipped);
  }

  private void recordDecision(String service, long now, ProviderSelection selection) {
    auditLog.record(
        new AuditEntry(now, AuditAction.SELECT_PROVIDER, service, ACTOR, 0L, selection.reason()));
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
