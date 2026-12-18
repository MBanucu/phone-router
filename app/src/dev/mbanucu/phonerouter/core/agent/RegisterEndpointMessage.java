package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Endpoint registration an admitted gadget sends after it spawns its tunnel. */
public record RegisterEndpointMessage(
    String service,
    TunnelProvider provider,
    String endpoint,
    long expiresAt,
    List<Candidate> candidates) {

  public RegisterEndpointMessage {
    requireText(service, "service");
    if (provider == null) {
      throw new IllegalArgumentException("provider must not be null");
    }
    RegistryValidation.requireAddress(endpoint, "endpoint");
    if (expiresAt <= 0) {
      throw new IllegalArgumentException("expiresAt must be positive: " + expiresAt);
    }
    if (candidates == null) {
      throw new IllegalArgumentException("candidates must not be null");
    }
    for (Candidate candidate : candidates) {
      if (candidate == null) {
        throw new IllegalArgumentException("candidate must not be null");
      }
    }
    candidates = List.copyOf(candidates);
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", service);
    fields.put("provider", provider.wireValue());
    fields.put("endpoint", endpoint);
    fields.put("expiresAt", expiresAt);
    fields.put("candidates", candidates.stream().map(Candidate::toFields).toList());
    return Json.stringify(fields);
  }

  public static RegisterEndpointMessage fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static RegisterEndpointMessage fromObject(JsonObject object) {
    List<Candidate> candidates = new ArrayList<>();
    for (JsonObject item : object.requireObjectList("candidates")) {
      candidates.add(Candidate.fromObject(item));
    }
    return new RegisterEndpointMessage(
        object.requireString("service"),
        TunnelProvider.fromWire(object.requireString("provider")),
        object.requireString("endpoint"),
        object.requireLong("expiresAt"),
        candidates);
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
