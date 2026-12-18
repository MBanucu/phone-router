package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import java.util.LinkedHashMap;
import java.util.Map;

/** Admission granted a lease to the agent. */
public record LeaseIssued(TunnelLease lease) implements AdmissionDecision {

  public LeaseIssued {
    if (lease == null) {
      throw new IllegalArgumentException("lease must not be null");
    }
  }

  @Override
  public boolean admitted() {
    return true;
  }

  @Override
  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("admitted", true);
    fields.put("lease", lease.toFields());
    return Json.stringify(fields);
  }
}
