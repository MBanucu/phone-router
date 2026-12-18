package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One endpoint registration for a service, fenced by its generation. */
public record Endpoint(
    String service,
    String gadget,
    TunnelProvider provider,
    TunnelOwner tunnelOwner,
    String endpoint,
    long generation,
    long issuedAt,
    long expiresAt,
    EndpointHealth health,
    long leaseExpiresAt,
    Optional<String> fallback,
    List<Candidate> candidates) {

  public Endpoint {
    RegistryValidation.requireText(service, "service");
    RegistryValidation.requireText(gadget, "gadget");
    RegistryValidation.requirePresent(provider, "provider");
    RegistryValidation.requirePresent(tunnelOwner, "tunnelOwner");
    RegistryValidation.requireAddress(endpoint, "endpoint");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    RegistryValidation.requireNonNegative(issuedAt, "issuedAt");
    if (expiresAt <= issuedAt) {
      throw new IllegalArgumentException("expiresAt must be after issuedAt");
    }
    RegistryValidation.requirePresent(health, "health");
    RegistryValidation.requireNonNegative(leaseExpiresAt, "leaseExpiresAt");
    RegistryValidation.requirePresent(fallback, "fallback");
    fallback.ifPresent(value -> RegistryValidation.requireAddress(value, "fallback"));
    RegistryValidation.requirePresent(candidates, "candidates");
    for (Candidate candidate : candidates) {
      RegistryValidation.requirePresent(candidate, "candidate");
    }
    candidates = List.copyOf(candidates);
  }

  /** True once either the endpoint lifetime or its rotation/lease deadline has passed. */
  public boolean isExpiredAt(long now) {
    return leaseExpiresAt <= now || expiresAt <= now;
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", service);
    fields.put("gadget", gadget);
    fields.put("provider", provider.wireValue());
    fields.put("tunnelOwner", tunnelOwner.wireValue());
    fields.put("endpoint", endpoint);
    fields.put("generation", generation);
    fields.put("issuedAt", issuedAt);
    fields.put("expiresAt", expiresAt);
    fields.put("health", health.wireValue());
    fields.put("leaseExpiresAt", leaseExpiresAt);
    fallback.ifPresent(value -> fields.put("fallback", value));
    fields.put("candidates", candidates.stream().map(Candidate::toFields).toList());
    return Json.stringify(fields);
  }

  public static Endpoint fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static Endpoint fromObject(JsonObject object) {
    List<Candidate> candidates = new ArrayList<>();
    for (JsonObject item : object.requireObjectList("candidates")) {
      candidates.add(Candidate.fromObject(item));
    }
    return new Endpoint(
        object.requireString("service"),
        object.requireString("gadget"),
        TunnelProvider.fromWire(object.requireString("provider")),
        TunnelOwner.fromWire(object.requireString("tunnelOwner")),
        object.requireString("endpoint"),
        object.requireLong("generation"),
        object.requireLong("issuedAt"),
        object.requireLong("expiresAt"),
        EndpointHealth.fromWire(object.requireString("health")),
        object.requireLong("leaseExpiresAt"),
        object.optionalString("fallback"),
        candidates);
  }
}
