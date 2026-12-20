package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphAttribute;
import dev.mbanucu.phonerouter.core.graph.GraphNode;
import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Android-free view model that turns a directory network graph into drawable canvas blocks. */
public final class GraphCanvasViewModel {
  static final String HEADLINE = "Directory network";
  static final String EMPTY_TEXT = "Start the directory to show network blocks";
  private static final String SEPARATOR = " \u00b7 ";

  public GraphCanvasModel view(NetworkGraph graph) {
    NetworkGraph required = Objects.requireNonNull(graph, "graph");
    Map<GraphNodeKind, List<GraphBlock>> grouped = new EnumMap<>(GraphNodeKind.class);
    for (GraphNode node : required.nodes()) {
      grouped.computeIfAbsent(node.kind(), kind -> new ArrayList<>()).add(blockFor(node));
    }
    List<GraphCanvasSection> sections = new ArrayList<>();
    for (GraphNodeKind kind : GraphNodeKind.values()) {
      List<GraphBlock> blocks = grouped.get(kind);
      if (blocks != null && !blocks.isEmpty()) {
        sections.add(new GraphCanvasSection(kind, sectionLabel(kind), blocks));
      }
    }
    int blockCount = 0;
    int serviceCount = 0;
    for (GraphCanvasSection section : sections) {
      blockCount += section.blocks().size();
      if (section.kind() == GraphNodeKind.SERVICE) {
        serviceCount += section.blocks().size();
      }
    }
    String summary =
        count(blockCount, "block", "blocks")
            + SEPARATOR
            + count(serviceCount, "service", "services")
            + SEPARATOR
            + count(required.connections().size(), "connection", "connections");
    return new GraphCanvasModel(HEADLINE, summary, EMPTY_TEXT, sections);
  }

  private static GraphBlock blockFor(GraphNode node) {
    return new GraphBlock(
        node.id(),
        node.kind(),
        node.label(),
        node.state(),
        node.health(),
        node.generation(),
        summaryFor(node));
  }

  private static String summaryFor(GraphNode node) {
    return switch (node.kind()) {
      case DEVICE -> attribute(node, "role");
      case GADGET -> attribute(node, "host");
      case SERVICE ->
          firstPresent(
              attribute(node, "publicPath"),
              attribute(node, "origin"),
              attribute(node, "upstream"),
              attribute(node, "protocol"));
      case ROUTE -> attribute(node, "publicPath");
      case LEASE -> attribute(node, "endpoint");
      case PROVIDER -> attribute(node, "protocols");
      case PROCESS ->
          "true".equals(attribute(node, "managed")) ? "managed" : attribute(node, "address");
    };
  }

  private static String count(int value, String singular, String plural) {
    return value + " " + (value == 1 ? singular : plural);
  }

  private static String sectionLabel(GraphNodeKind kind) {
    return switch (kind) {
      case DEVICE -> "Devices";
      case GADGET -> "Gadgets";
      case SERVICE -> "Services";
      case ROUTE -> "Routes";
      case LEASE -> "Leases";
      case PROVIDER -> "Providers";
      case PROCESS -> "Processes";
    };
  }

  private static String attribute(GraphNode node, String name) {
    for (GraphAttribute attribute : node.attributes()) {
      if (attribute.name().equals(name)) {
        return attribute.value();
      }
    }
    return "";
  }

  private static String firstPresent(String... values) {
    for (String value : values) {
      if (!value.isBlank()) {
        return value;
      }
    }
    return "";
  }
}
