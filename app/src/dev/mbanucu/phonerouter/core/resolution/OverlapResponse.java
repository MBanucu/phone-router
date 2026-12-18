package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import java.util.LinkedHashMap;
import java.util.Map;

/** Lookup answer while an old endpoint still serves beside its replacement. */
public record OverlapResponse(String primary, String fallback, long retireAfter) {

  public OverlapResponse {
    requireText(primary, "primary");
    requireText(fallback, "fallback");
    if (retireAfter < 0) {
      throw new IllegalArgumentException("retireAfter must not be negative: " + retireAfter);
    }
  }

  /** Picks the higher generation as primary and retires the older one when it expires. */
  public static OverlapResponse between(Endpoint first, Endpoint second) {
    requireEndpoint(first, "first");
    requireEndpoint(second, "second");
    if (!first.service().equals(second.service())) {
      throw new IllegalArgumentException(
          "overlap endpoints must share a service: " + first.service() + " vs " + second.service());
    }
    if (first.generation() == second.generation()) {
      throw new IllegalArgumentException(
          "overlap endpoints must have distinct generations: " + first.generation());
    }
    Endpoint newer = first.generation() > second.generation() ? first : second;
    Endpoint older = newer == first ? second : first;
    return new OverlapResponse(newer.endpoint(), older.endpoint(), older.expiresAt());
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("primary", primary);
    fields.put("fallback", fallback);
    fields.put("retireAfter", retireAfter);
    return Json.stringify(fields);
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }

  private static void requireEndpoint(Endpoint endpoint, String fieldName) {
    if (endpoint == null) {
      throw new IllegalArgumentException(fieldName + " endpoint must not be null");
    }
  }
}
