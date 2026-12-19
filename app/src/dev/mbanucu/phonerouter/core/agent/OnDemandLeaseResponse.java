package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Publisher answer carrying one endpoint lease URL back to the directory. */
public record OnDemandLeaseResponse(
    String requestId,
    String service,
    TunnelProvider provider,
    String endpoint,
    long generation,
    long expiresAt) {
  public static final String MESSAGE_TYPE = "lease.response";
  private static final Set<String> FIELDS =
      Set.of("type", "requestId", "service", "provider", "endpoint", "generation", "expiresAt");

  public OnDemandLeaseResponse {
    LeaseWireValidation.requireRequestId(requestId);
    LeaseWireValidation.requireService(service);
    if (provider == null || provider == TunnelProvider.AUTO) {
      throw new IllegalArgumentException("provider must be a concrete tunnel provider");
    }
    RegistryValidation.requireAddress(endpoint, "endpoint");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    if (expiresAt <= 0) {
      throw new IllegalArgumentException("expiresAt must be positive: " + expiresAt);
    }
  }

  public OnDemandLease toLease() {
    return new OnDemandLease(service, provider, endpoint, generation, expiresAt);
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", MESSAGE_TYPE);
    fields.put("requestId", requestId);
    fields.put("service", service);
    fields.put("provider", provider.wireValue());
    fields.put("endpoint", endpoint);
    fields.put("generation", generation);
    fields.put("expiresAt", expiresAt);
    return Json.stringify(fields);
  }

  public static OnDemandLeaseResponse fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static OnDemandLeaseResponse fromObject(JsonObject object) {
    object.requireExactFields(FIELDS);
    if (!MESSAGE_TYPE.equals(object.requireString("type"))) {
      throw new IllegalArgumentException("type must be " + MESSAGE_TYPE);
    }
    return new OnDemandLeaseResponse(
        object.requireString("requestId"),
        object.requireString("service"),
        TunnelProvider.fromWire(object.requireString("provider")),
        object.requireString("endpoint"),
        object.requireLong("generation"),
        object.requireLong("expiresAt"));
  }
}
