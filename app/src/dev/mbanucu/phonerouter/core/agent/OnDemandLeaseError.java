package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Publisher refusal for an on-demand lease request; the directory fails closed. */
public record OnDemandLeaseError(String requestId, String service, String code, String reason) {
  public static final String MESSAGE_TYPE = "lease.error";
  private static final Set<String> FIELDS =
      Set.of("type", "requestId", "service", "code", "reason");

  public OnDemandLeaseError {
    LeaseWireValidation.requireRequestId(requestId);
    LeaseWireValidation.requireService(service);
    LeaseWireValidation.requireMessageText(code, "code", LeaseWireValidation.MAX_CODE_BYTES);
    LeaseWireValidation.requireMessageText(reason, "reason", LeaseWireValidation.MAX_REASON_BYTES);
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", MESSAGE_TYPE);
    fields.put("requestId", requestId);
    fields.put("service", service);
    fields.put("code", code);
    fields.put("reason", reason);
    return Json.stringify(fields);
  }

  public static OnDemandLeaseError fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static OnDemandLeaseError fromObject(JsonObject object) {
    object.requireExactFields(FIELDS);
    if (!MESSAGE_TYPE.equals(object.requireString("type"))) {
      throw new IllegalArgumentException("type must be " + MESSAGE_TYPE);
    }
    return new OnDemandLeaseError(
        object.requireString("requestId"),
        object.requireString("service"),
        object.requireString("code"),
        object.requireString("reason"));
  }
}
