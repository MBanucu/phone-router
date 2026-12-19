package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/** One block (node) in the directory network graph. */
public record GraphNode(
    String id,
    GraphNodeKind kind,
    String label,
    GraphState state,
    EndpointHealth health,
    OptionalLong generation,
    List<GraphAttribute> attributes) {

  public GraphNode {
    RegistryValidation.requireText(id, "id");
    GraphValidation.require(kind, "kind");
    RegistryValidation.requireText(label, "label");
    GraphValidation.require(state, "state");
    GraphValidation.require(health, "health");
    GraphValidation.require(generation, "generation");
    if (generation.isPresent() && generation.getAsLong() < 0) {
      throw new IllegalArgumentException(
          "generation must not be negative: " + generation.getAsLong());
    }
    attributes = validatedAttributes(attributes);
  }

  public GraphNode(String id, GraphNodeKind kind, String label, GraphState state) {
    this(id, kind, label, state, EndpointHealth.UNKNOWN, OptionalLong.empty(), List.of());
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("id", id);
    fields.put("kind", kind.wireValue());
    fields.put("label", label);
    fields.put("state", state.wireValue());
    fields.put("health", health.wireValue());
    generation.ifPresent(value -> fields.put("generation", value));
    fields.put("attributes", attributes.stream().map(GraphAttribute::toFields).toList());
    return fields;
  }

  static List<GraphAttribute> validatedAttributes(List<GraphAttribute> attributes) {
    GraphValidation.require(attributes, "attributes");
    HashSet<String> names = new HashSet<>();
    for (GraphAttribute attribute : attributes) {
      GraphValidation.require(attribute, "attribute");
      if (!names.add(attribute.name())) {
        throw new IllegalArgumentException("duplicate attribute: " + attribute.name());
      }
    }
    return List.copyOf(attributes);
  }
}
