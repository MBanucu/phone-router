package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphConnection;
import dev.mbanucu.phonerouter.core.graph.GraphNode;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** Android-free screen-reader text for the graph diagram, its targets and detail pages. */
public final class GraphAccessibility {
  private static final String SEPARATOR = " \u00b7 ";
  private static final String LIST_SEPARATOR = ", ";

  private GraphAccessibility() {}

  public static String diagramDescription(NetworkGraph graph) {
    NetworkGraph required = Objects.requireNonNull(graph, "graph");
    StringBuilder text = new StringBuilder();
    text.append("Network diagram: ")
        .append(count(required.nodes().size(), "block"))
        .append(", ")
        .append(count(required.connections().size(), "connection"))
        .append('.');
    if (!required.nodes().isEmpty()) {
      text.append(" Blocks: ");
      appendJoined(text, required.nodes(), GraphAccessibility::blockSentence);
      text.append('.');
    }
    if (!required.connections().isEmpty()) {
      text.append(" Connections: ");
      appendJoined(
          text, required.connections(), connection -> connectionSentence(required, connection));
      text.append('.');
    }
    return text.toString();
  }

  public static List<GraphAccessibleEntry> entries(NetworkGraph graph) {
    NetworkGraph required = Objects.requireNonNull(graph, "graph");
    List<GraphAccessibleEntry> entries = new ArrayList<>();
    for (GraphNode node : required.nodes()) {
      entries.add(
          new GraphAccessibleEntry(
              node.id(),
              GraphDetailTargetType.NODE,
              GraphDetailViewModel.nodeKindLabel(node.kind()),
              node.label(),
              GraphDetailViewModel.nodeSubtitle(node),
              blockSentence(node)));
    }
    for (GraphConnection connection : required.connections()) {
      entries.add(
          new GraphAccessibleEntry(
              connection.id(),
              GraphDetailTargetType.CONNECTION,
              GraphDetailViewModel.connectionTypeLabel(connection.kind()),
              connection.label(),
              GraphDetailViewModel.connectionRelation(required, connection),
              connectionSentence(required, connection)));
    }
    return List.copyOf(entries);
  }

  public static String detailDescription(GraphDetailPage page) {
    GraphDetailPage required = Objects.requireNonNull(page, "page");
    return "Detail for "
        + required.typeLabel()
        + " "
        + required.title()
        + ", "
        + required.subtitle().replace(SEPARATOR, LIST_SEPARATOR);
  }

  public static String linkDescription(GraphDetailLink link) {
    GraphDetailLink required = Objects.requireNonNull(link, "link");
    return "Open "
        + required.typeLabel()
        + " "
        + required.title()
        + ", "
        + required.subtitle().replace(SEPARATOR, LIST_SEPARATOR);
  }

  private static String blockSentence(GraphNode node) {
    StringBuilder text =
        new StringBuilder(GraphDetailViewModel.nodeKindLabel(node.kind()))
            .append(' ')
            .append(node.label())
            .append(", state ")
            .append(node.state().wireValue());
    if (node.health() != EndpointHealth.UNKNOWN) {
      text.append(", health ").append(node.health().wireValue());
    }
    node.generation().ifPresent(value -> text.append(", generation ").append(value));
    return text.toString();
  }

  private static String connectionSentence(NetworkGraph graph, GraphConnection connection) {
    StringBuilder text =
        new StringBuilder(GraphDetailViewModel.connectionTypeLabel(connection.kind()))
            .append(' ')
            .append(connection.label())
            .append(" from ")
            .append(GraphDetailViewModel.nodeLabel(graph, connection.from()))
            .append(" to ")
            .append(GraphDetailViewModel.nodeLabel(graph, connection.to()))
            .append(", protocol ")
            .append(connection.protocol())
            .append(", ")
            .append(connection.direction().wireValue())
            .append(", state ")
            .append(connection.state().wireValue());
    if (connection.health() != EndpointHealth.UNKNOWN) {
      text.append(", health ").append(connection.health().wireValue());
    }
    connection.generation().ifPresent(value -> text.append(", generation ").append(value));
    return text.toString();
  }

  private static String count(int amount, String noun) {
    return amount + " " + noun + (amount == 1 ? "" : "s");
  }

  private static <T> void appendJoined(
      StringBuilder text, List<T> items, Function<T, String> sentence) {
    for (int index = 0; index < items.size(); index++) {
      if (index > 0) {
        text.append("; ");
      }
      text.append(sentence.apply(items.get(index)));
    }
  }
}
