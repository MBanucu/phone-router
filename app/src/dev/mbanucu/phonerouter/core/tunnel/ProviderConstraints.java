package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * What a service needs from its tunnel: transport protocol, the maximum lifetime it needs and
 * whether browsers must not see a provider interstitial.
 */
public record ProviderConstraints(
    TunnelProtocol protocol, Optional<Duration> requiredLifetime, boolean noInterstitial) {

  public ProviderConstraints {
    if (protocol == null) {
      throw new IllegalArgumentException("protocol must not be null");
    }
    if (requiredLifetime == null) {
      throw new IllegalArgumentException("requiredLifetime must not be null");
    }
    if (requiredLifetime.isPresent()
        && (requiredLifetime.get().isZero() || requiredLifetime.get().isNegative())) {
      throw new IllegalArgumentException(
          "requiredLifetime must be positive: " + requiredLifetime.get());
    }
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("protocol", protocol.wireValue());
    requiredLifetime.ifPresent(
        duration -> fields.put("requiredLifetimeSeconds", duration.getSeconds()));
    fields.put("noInterstitial", noInterstitial);
    return fields;
  }

  public static ProviderConstraints fromObject(JsonObject object) {
    TunnelProtocol protocol = TunnelProtocol.fromWire(object.requireString("protocol"));
    Optional<Duration> requiredLifetime =
        object.optionalLong("requiredLifetimeSeconds").map(Duration::ofSeconds);
    boolean noInterstitial = object.optionalBoolean("noInterstitial").orElse(false);
    return new ProviderConstraints(protocol, requiredLifetime, noInterstitial);
  }
}
