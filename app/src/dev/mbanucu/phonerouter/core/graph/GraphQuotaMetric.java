package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import java.util.LinkedHashMap;
import java.util.Map;

/** One usage counter against its limit for a provider quota arrow. */
public record GraphQuotaMetric(String name, long used, long limit) {

  public GraphQuotaMetric {
    RegistryValidation.requireText(name, "name");
    if (used < 0) {
      throw new IllegalArgumentException("used must not be negative: " + used);
    }
    if (limit <= 0) {
      throw new IllegalArgumentException("limit must be positive: " + limit);
    }
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("name", name);
    fields.put("used", used);
    fields.put("limit", limit);
    return fields;
  }
}
