package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One subscribed service in an event snapshot: its current endpoint, or generation 0 when absent.
 */
public record ServiceSnapshot(String service, Optional<Endpoint> endpoint, boolean resync) {
  public static final long ABSENT_GENERATION = 0L;

  public ServiceSnapshot(String service, Optional<Endpoint> endpoint) {
    this(service, endpoint, false);
  }

  public ServiceSnapshot {
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    Objects.requireNonNull(endpoint, "endpoint");
    endpoint.ifPresent(value -> requireMatchingService(service, value));
  }

  public long generation() {
    return endpoint.map(Endpoint::generation).orElse(ABSENT_GENERATION);
  }

  Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", service);
    fields.put("generation", generation());
    if (resync) {
      fields.put("resync", true);
    }
    endpoint.ifPresent(value -> appendLookupFields(fields, value));
    return fields;
  }

  private static void appendLookupFields(Map<String, Object> fields, Endpoint endpoint) {
    fields.put("endpoint", endpoint.endpoint());
    fields.put("provider", endpoint.provider().wireValue());
    fields.put("issuedAt", endpoint.issuedAt());
    fields.put("expiresAt", endpoint.expiresAt());
    fields.put("health", endpoint.health().wireValue());
    endpoint.fallback().ifPresent(value -> fields.put("fallback", value));
    fields.put("candidates", endpoint.candidates().stream().map(Candidate::toFields).toList());
  }

  private static void requireMatchingService(String service, Endpoint endpoint) {
    if (!service.equals(endpoint.service())) {
      throw new IllegalArgumentException(
          "endpoint service must match snapshot service: " + service);
    }
  }
}
