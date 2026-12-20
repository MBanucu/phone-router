package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.GraphState;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.Objects;
import java.util.OptionalLong;

/** One drawable block derived from a directory network graph node. */
public record GraphBlock(
    String id,
    GraphNodeKind kind,
    String label,
    GraphState state,
    EndpointHealth health,
    OptionalLong generation,
    String summary) {

  private static final String SEPARATOR = " \u00b7 ";

  public GraphBlock {
    requireText(id, "id");
    Objects.requireNonNull(kind, "kind");
    requireText(label, "label");
    Objects.requireNonNull(state, "state");
    Objects.requireNonNull(health, "health");
    Objects.requireNonNull(generation, "generation");
    if (generation.isPresent() && generation.getAsLong() < 0) {
      throw new IllegalArgumentException(
          "generation must not be negative: " + generation.getAsLong());
    }
    Objects.requireNonNull(summary, "summary");
  }

  public String kindLabel() {
    return switch (kind) {
      case DEVICE -> "Device";
      case GADGET -> "Gadget";
      case SERVICE -> "Service";
      case ROUTE -> "Route";
      case LEASE -> "Lease";
      case PROVIDER -> "Provider";
      case PROCESS -> "Process";
    };
  }

  public String detail() {
    StringBuilder detail = new StringBuilder(state.wireValue());
    if (health != EndpointHealth.UNKNOWN) {
      detail.append(SEPARATOR).append(health.wireValue());
    }
    generation.ifPresent(value -> detail.append(SEPARATOR).append("gen ").append(value));
    if (!summary.isBlank()) {
      detail.append(SEPARATOR).append(summary);
    }
    return detail.toString();
  }

  public GraphCanvasTone tone() {
    if (health == EndpointHealth.UNHEALTHY || state == GraphState.EXPIRED) {
      return GraphCanvasTone.CRITICAL;
    }
    if (state == GraphState.DISCONNECTED) {
      return GraphCanvasTone.WARNING;
    }
    if (health == EndpointHealth.HEALTHY
        || state == GraphState.ACTIVE
        || state == GraphState.CONNECTED) {
      return GraphCanvasTone.OK;
    }
    return GraphCanvasTone.MUTED;
  }

  private static void requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
  }
}
