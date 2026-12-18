package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;

/** Admission lease granted to a gadget: next generation and rotation deadline. */
public record TunnelLease(String leaseId, long generation, long rotateBy) {

  public TunnelLease {
    requireText(leaseId, "leaseId");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    if (rotateBy < 0) {
      throw new IllegalArgumentException("rotateBy must not be negative: " + rotateBy);
    }
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("leaseId", leaseId);
    fields.put("generation", generation);
    fields.put("rotateBy", rotateBy);
    return fields;
  }

  public static TunnelLease fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static TunnelLease fromObject(JsonObject object) {
    return new TunnelLease(
        object.requireString("leaseId"),
        object.requireLong("generation"),
        object.requireLong("rotateBy"));
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
