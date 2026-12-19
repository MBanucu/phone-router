package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import java.util.LinkedHashMap;
import java.util.Map;

/** One named detail attribute shown on a graph block or arrow detail page. */
public record GraphAttribute(String name, String value) {

  public GraphAttribute {
    RegistryValidation.requireText(name, "name");
    RegistryValidation.requireText(value, "value");
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("name", name);
    fields.put("value", value);
    return fields;
  }
}
