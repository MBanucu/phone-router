package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.LinkedHashMap;
import java.util.Map;

/** Heartbeat an admitted gadget sends to keep its tunnel lease alive. */
public record HeartbeatMessage(String service, long generation, EndpointHealth health) {

  public HeartbeatMessage {
    requireText(service, "service");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    requirePresent(health, "health");
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", service);
    fields.put("generation", generation);
    fields.put("health", health.wireValue());
    return Json.stringify(fields);
  }

  public static HeartbeatMessage fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static HeartbeatMessage fromObject(JsonObject object) {
    return new HeartbeatMessage(
        object.requireString("service"),
        object.requireLong("generation"),
        EndpointHealth.fromWire(object.requireString("health")));
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }

  private static void requirePresent(Object value, String fieldName) {
    if (value == null) {
      throw new IllegalArgumentException(fieldName + " must not be null");
    }
  }
}
