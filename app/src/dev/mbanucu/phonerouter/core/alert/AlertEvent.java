package dev.mbanucu.phonerouter.core.alert;

import dev.mbanucu.phonerouter.core.json.Json;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One alert condition. The reason is a bounded lowercase code, never a raw exception message, URL
 * or address, so payloads cannot leak secrets or private paths (#85).
 */
public record AlertEvent(AlertType type, String service, long occurredAt, String reason) {
  private static final String SERVICE_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,127}";
  private static final String REASON_PATTERN = "[a-z][a-z0-9-]{0,63}";

  public AlertEvent {
    Objects.requireNonNull(type, "type");
    if (service == null || !service.matches(SERVICE_PATTERN)) {
      throw new IllegalArgumentException("alert service must be a safe identifier");
    }
    if (occurredAt < 0) {
      throw new IllegalArgumentException("occurredAt must not be negative: " + occurredAt);
    }
    if (reason == null || !reason.matches(REASON_PATTERN)) {
      throw new IllegalArgumentException("alert reason must be a lowercase code");
    }
  }

  public static AlertEvent rotation(String service, long occurredAt, String reason) {
    return new AlertEvent(AlertType.ROTATION, service, occurredAt, reason);
  }

  public static AlertEvent failure(String service, long occurredAt, String reason) {
    return new AlertEvent(AlertType.FAILURE, service, occurredAt, reason);
  }

  public static AlertEvent leak(String service, long occurredAt, String reason) {
    return new AlertEvent(AlertType.LEAK, service, occurredAt, reason);
  }

  public AlertSeverity severity() {
    return type.severity();
  }

  public String dedupeKey() {
    return type.wireValue() + ":" + service + ":" + reason;
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", type.wireValue());
    fields.put("severity", severity().wireValue());
    fields.put("service", service);
    fields.put("occurredAt", occurredAt);
    fields.put("reason", reason);
    return Json.stringify(fields);
  }
}
