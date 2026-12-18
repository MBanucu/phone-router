package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** One logged endpoint event with its replay sequence number. */
public record EndpointEvent(long seq, String type, Endpoint endpoint, long occurredAt) {
  public static final String ENDPOINT_CHANGED = "endpoint.changed";

  public EndpointEvent {
    if (seq < 1) {
      throw new IllegalArgumentException("seq must be at least 1: " + seq);
    }
    if (type == null || type.isBlank()) {
      throw new IllegalArgumentException("type must not be blank");
    }
    Objects.requireNonNull(endpoint, "endpoint");
    if (occurredAt < 0) {
      throw new IllegalArgumentException("occurredAt must not be negative: " + occurredAt);
    }
  }

  public String service() {
    return endpoint.service();
  }

  public long generation() {
    return endpoint.generation();
  }

  /** Wire event without endpoint internals; carries seq so clients can spot duplicates. */
  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", type);
    fields.put("service", endpoint.service());
    fields.put("generation", endpoint.generation());
    fields.put("endpoint", endpoint.endpoint());
    fields.put("provider", endpoint.provider().wireValue());
    fields.put("issuedAt", endpoint.issuedAt());
    fields.put("expiresAt", endpoint.expiresAt());
    fields.put("health", endpoint.health().wireValue());
    endpoint.fallback().ifPresent(value -> fields.put("fallback", value));
    fields.put("candidates", endpoint.candidates().stream().map(Candidate::toFields).toList());
    fields.put("seq", seq);
    return Json.stringify(fields);
  }
}
