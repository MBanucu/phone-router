package dev.mbanucu.phonerouter.core.health;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-service health strategy: ordered probes plus first-success or all-must-pass mode. */
public record HealthProbeStrategy(List<HealthProbeKind> probes, HealthStrategyMode mode) {

  public HealthProbeStrategy {
    if (probes == null) {
      throw new IllegalArgumentException("probes must not be null");
    }
    if (probes.isEmpty()) {
      throw new IllegalArgumentException("probes must not be empty");
    }
    List<HealthProbeKind> ordered = new ArrayList<>();
    for (HealthProbeKind kind : probes) {
      if (kind == null) {
        throw new IllegalArgumentException("probe kind must not be null");
      }
      if (ordered.contains(kind)) {
        throw new IllegalArgumentException("duplicate probe: " + kind.wireValue());
      }
      ordered.add(kind);
    }
    probes = List.copyOf(ordered);
    if (mode == null) {
      throw new IllegalArgumentException("mode must not be null");
    }
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("probes", probes.stream().map(HealthProbeKind::wireValue).toList());
    fields.put("mode", mode.wireValue());
    return fields;
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public static HealthProbeStrategy fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static HealthProbeStrategy fromObject(JsonObject object) {
    List<HealthProbeKind> probes = new ArrayList<>();
    for (String probe : object.requireStringList("probes")) {
      probes.add(HealthProbeKind.fromWire(probe));
    }
    HealthStrategyMode mode =
        object
            .optionalString("mode")
            .map(HealthStrategyMode::fromWire)
            .orElse(HealthStrategyMode.FIRST_SUCCESS);
    return new HealthProbeStrategy(probes, mode);
  }
}
