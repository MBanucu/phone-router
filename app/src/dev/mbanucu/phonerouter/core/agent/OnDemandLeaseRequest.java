package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Directory request over the agent socket asking the publisher for today's lease URL. */
public record OnDemandLeaseRequest(String requestId, String service, long deadline) {
  public static final String MESSAGE_TYPE = "lease.request";
  private static final Set<String> FIELDS = Set.of("type", "requestId", "service", "deadline");

  public OnDemandLeaseRequest {
    LeaseWireValidation.requireRequestId(requestId);
    LeaseWireValidation.requireService(service);
    if (deadline <= 0) {
      throw new IllegalArgumentException("deadline must be positive: " + deadline);
    }
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", MESSAGE_TYPE);
    fields.put("requestId", requestId);
    fields.put("service", service);
    fields.put("deadline", deadline);
    return Json.stringify(fields);
  }

  public static OnDemandLeaseRequest fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static OnDemandLeaseRequest fromObject(JsonObject object) {
    object.requireExactFields(FIELDS);
    if (!MESSAGE_TYPE.equals(object.requireString("type"))) {
      throw new IllegalArgumentException("type must be " + MESSAGE_TYPE);
    }
    return new OnDemandLeaseRequest(
        object.requireString("requestId"),
        object.requireString("service"),
        object.requireLong("deadline"));
  }
}
