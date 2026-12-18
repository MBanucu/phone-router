package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import java.util.LinkedHashMap;
import java.util.Map;

/** Admission refused the manifest; the reason names the violated rule. */
public record AdmissionRefused(String reason) implements AdmissionDecision {

  public AdmissionRefused {
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("reason must not be blank");
    }
  }

  @Override
  public boolean admitted() {
    return false;
  }

  @Override
  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("admitted", false);
    fields.put("reason", reason);
    return Json.stringify(fields);
  }
}
