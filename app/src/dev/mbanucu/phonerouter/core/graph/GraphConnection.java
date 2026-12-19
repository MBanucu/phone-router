package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/** One communication arrow (connection) between two directory network graph blocks. */
public record GraphConnection(
    String id,
    GraphConnectionKind kind,
    String label,
    String from,
    String to,
    String protocol,
    GraphDirection direction,
    GraphState state,
    EndpointHealth health,
    OptionalLong generation,
    List<GraphAttribute> attributes,
    Optional<GraphQuota> quota) {

  public GraphConnection {
    RegistryValidation.requireText(id, "id");
    GraphValidation.require(kind, "kind");
    RegistryValidation.requireText(label, "label");
    RegistryValidation.requireText(from, "from");
    RegistryValidation.requireText(to, "to");
    if (from.equals(to)) {
      throw new IllegalArgumentException("connection must not be a self-loop: " + from);
    }
    RegistryValidation.requireText(protocol, "protocol");
    GraphValidation.require(direction, "direction");
    GraphValidation.require(state, "state");
    GraphValidation.require(health, "health");
    GraphValidation.require(generation, "generation");
    if (generation.isPresent() && generation.getAsLong() < 0) {
      throw new IllegalArgumentException(
          "generation must not be negative: " + generation.getAsLong());
    }
    attributes = GraphNode.validatedAttributes(attributes);
    GraphValidation.require(quota, "quota");
  }

  public GraphConnection(
      String id,
      GraphConnectionKind kind,
      String label,
      String from,
      String to,
      String protocol,
      GraphDirection direction,
      GraphState state) {
    this(
        id,
        kind,
        label,
        from,
        to,
        protocol,
        direction,
        state,
        EndpointHealth.UNKNOWN,
        OptionalLong.empty(),
        List.of(),
        Optional.empty());
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("id", id);
    fields.put("kind", kind.wireValue());
    fields.put("label", label);
    fields.put("from", from);
    fields.put("to", to);
    fields.put("protocol", protocol);
    fields.put("direction", direction.wireValue());
    fields.put("state", state.wireValue());
    fields.put("health", health.wireValue());
    generation.ifPresent(value -> fields.put("generation", value));
    fields.put("attributes", attributes.stream().map(GraphAttribute::toFields).toList());
    quota.ifPresent(value -> fields.put("quota", value.toFields()));
    return fields;
  }
}
