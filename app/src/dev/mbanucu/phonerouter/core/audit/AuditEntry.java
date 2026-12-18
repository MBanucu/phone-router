package dev.mbanucu.phonerouter.core.audit;

import dev.mbanucu.phonerouter.core.json.Json;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One audit log row: who did which action to a service, when, at which generation, and why when the
 * action records a decision.
 */
public record AuditEntry(
    long occurredAt,
    AuditAction action,
    String service,
    String actor,
    long generation,
    String reason) {

  public AuditEntry(
      long occurredAt, AuditAction action, String service, String actor, long generation) {
    this(occurredAt, action, service, actor, generation, "");
  }

  public AuditEntry {
    if (occurredAt < 0) {
      throw new IllegalArgumentException("occurredAt must not be negative: " + occurredAt);
    }
    if (action == null) {
      throw new IllegalArgumentException("action must not be null");
    }
    requireText(service, "service");
    requireText(actor, "actor");
    if (generation < 0) {
      throw new IllegalArgumentException("generation must not be negative: " + generation);
    }
    if (reason == null) {
      throw new IllegalArgumentException("reason must not be null");
    }
    reason = reason.strip();
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("occurredAt", occurredAt);
    fields.put("action", action.wireValue());
    fields.put("service", service);
    fields.put("actor", actor);
    fields.put("generation", generation);
    if (!reason.isEmpty()) {
      fields.put("reason", reason);
    }
    return Json.stringify(fields);
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
