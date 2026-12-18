package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.health.HealthProbeKind;
import dev.mbanucu.phonerouter.core.health.HealthProbeStrategy;
import dev.mbanucu.phonerouter.core.health.HealthStrategyMode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Per-endpoint-scheme health probe strategies for through-tunnel checks. */
public final class TunnelHealthStrategies {
  private final Map<String, HealthProbeStrategy> byScheme;

  public TunnelHealthStrategies(Map<String, HealthProbeStrategy> byScheme) {
    if (byScheme == null) {
      throw new IllegalArgumentException("byScheme must not be null");
    }
    Map<String, HealthProbeStrategy> normalized = new LinkedHashMap<>();
    for (Map.Entry<String, HealthProbeStrategy> entry : byScheme.entrySet()) {
      String scheme = entry.getKey();
      if (scheme == null || scheme.isBlank()) {
        throw new IllegalArgumentException("scheme must not be blank");
      }
      if (entry.getValue() == null) {
        throw new IllegalArgumentException("strategy must not be null for scheme: " + scheme);
      }
      String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
      if (normalized.containsKey(normalizedScheme)) {
        throw new IllegalArgumentException("duplicate scheme: " + normalizedScheme);
      }
      normalized.put(normalizedScheme, entry.getValue());
    }
    if (normalized.isEmpty()) {
      throw new IllegalArgumentException("byScheme must not be empty");
    }
    this.byScheme = Collections.unmodifiableMap(normalized);
  }

  public static TunnelHealthStrategies defaults() {
    Map<String, HealthProbeStrategy> schemes = new LinkedHashMap<>();
    schemes.put("http", strategy(HealthProbeKind.HTTP));
    schemes.put("https", strategy(HealthProbeKind.HTTP));
    schemes.put("tcp", strategy(HealthProbeKind.TCP));
    return new TunnelHealthStrategies(schemes);
  }

  public Optional<HealthProbeStrategy> forScheme(String scheme) {
    if (scheme == null || scheme.isBlank()) {
      return Optional.empty();
    }
    return Optional.ofNullable(byScheme.get(scheme.toLowerCase(Locale.ROOT)));
  }

  public Map<String, HealthProbeStrategy> byScheme() {
    return byScheme;
  }

  private static HealthProbeStrategy strategy(HealthProbeKind kind) {
    return new HealthProbeStrategy(List.of(kind), HealthStrategyMode.FIRST_SUCCESS);
  }
}
