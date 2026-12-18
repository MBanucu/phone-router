package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a gadget declares before admission: service, tunnel owner, preference, constraints,
 * upstream.
 */
public record AgentManifest(
    String service,
    TunnelOwner tunnelOwner,
    List<TunnelProvider> prefer,
    Map<String, Object> constraints,
    String upstream) {

  public AgentManifest {
    requireText(service, "service");
    requirePresent(tunnelOwner, "tunnelOwner");
    requirePresent(prefer, "prefer");
    requirePresent(constraints, "constraints");
    requireText(upstream, "upstream");
    prefer = List.copyOf(prefer);
    for (TunnelProvider provider : prefer) {
      requirePresent(provider, "prefer provider");
    }
    constraints = Collections.unmodifiableMap(new LinkedHashMap<>(constraints));
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", service);
    fields.put("tunnelOwner", tunnelOwner.wireValue());
    fields.put("prefer", prefer.stream().map(TunnelProvider::wireValue).toList());
    fields.put("constraints", constraints);
    fields.put("upstream", upstream);
    return Json.stringify(fields);
  }

  public static AgentManifest fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static AgentManifest fromObject(JsonObject object) {
    List<TunnelProvider> prefer = new ArrayList<>();
    for (String provider : object.optionalStringList("prefer")) {
      prefer.add(TunnelProvider.fromWire(provider));
    }
    TunnelOwner tunnelOwner =
        object
            .optionalString("tunnelOwner")
            .map(TunnelOwner::fromWire)
            .orElse(TunnelOwner.SUPERVISED);
    return new AgentManifest(
        object.requireString("service"),
        tunnelOwner,
        prefer,
        object.optionalObject("constraints"),
        object.requireString("upstream"));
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
