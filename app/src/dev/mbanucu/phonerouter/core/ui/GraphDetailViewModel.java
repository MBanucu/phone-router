package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphAttribute;
import dev.mbanucu.phonerouter.core.graph.GraphConnection;
import dev.mbanucu.phonerouter.core.graph.GraphConnectionKind;
import dev.mbanucu.phonerouter.core.graph.GraphDirection;
import dev.mbanucu.phonerouter.core.graph.GraphNode;
import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.GraphQuota;
import dev.mbanucu.phonerouter.core.graph.GraphQuotaMetric;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Android-free view model that turns one tapped block or arrow id into a detail page. */
public final class GraphDetailViewModel {
  private static final String SEPARATOR = " \u00b7 ";
  private static final String FORWARD_ARROW = " \u2192 ";
  private static final String BIDIRECTIONAL_ARROW = " \u2194 ";
  private static final Map<String, String> METRIC_LABELS =
      Map.of(
          "http_requests", "HTTP requests",
          "bytes_out", "Bytes out",
          "tcp_connections", "TCP connections");

  public Optional<GraphDetailPage> detail(NetworkGraph graph, String targetId) {
    NetworkGraph required = Objects.requireNonNull(graph, "graph");
    String id = requireId(targetId);
    GraphNode node = findNode(required, id);
    if (node != null) {
      return Optional.of(nodePage(required, node));
    }
    GraphConnection connection = findConnection(required, id);
    if (connection != null) {
      return Optional.of(connectionPage(required, connection));
    }
    return Optional.empty();
  }

  private static GraphDetailPage nodePage(NetworkGraph graph, GraphNode node) {
    List<GraphDetailSection> sections = new ArrayList<>();
    sections.add(new GraphDetailSection("Status", statusFields(node)));
    if (!node.attributes().isEmpty()) {
      sections.add(new GraphDetailSection("Details", attributeFields(node.attributes())));
    }
    List<GraphDetailLink> links = new ArrayList<>();
    for (GraphConnection connection : graph.connections()) {
      if (connection.from().equals(node.id()) || connection.to().equals(node.id())) {
        links.add(connectionLink(graph, connection));
      }
    }
    return new GraphDetailPage(
        node.id(),
        GraphDetailTargetType.NODE,
        nodeKindLabel(node.kind()),
        node.label(),
        nodeSubtitle(node),
        node.state(),
        node.health(),
        sections,
        "Connections",
        links);
  }

  private static List<GraphDetailField> statusFields(GraphNode node) {
    List<GraphDetailField> fields = new ArrayList<>();
    fields.add(new GraphDetailField("Id", node.id()));
    fields.add(new GraphDetailField("State", node.state().wireValue()));
    fields.add(new GraphDetailField("Health", node.health().wireValue()));
    node.generation()
        .ifPresent(value -> fields.add(new GraphDetailField("Generation", Long.toString(value))));
    return fields;
  }

  private static GraphDetailPage connectionPage(NetworkGraph graph, GraphConnection connection) {
    List<GraphDetailSection> sections = new ArrayList<>();
    sections.add(new GraphDetailSection("Connection", connectionFields(graph, connection)));
    if (!connection.attributes().isEmpty()) {
      sections.add(new GraphDetailSection("Details", attributeFields(connection.attributes())));
    }
    connection
        .quota()
        .ifPresent(quota -> sections.add(new GraphDetailSection("Quota", quotaFields(quota))));
    List<GraphDetailLink> links = new ArrayList<>();
    links.add(nodeLink(findNode(graph, connection.from())));
    links.add(nodeLink(findNode(graph, connection.to())));
    return new GraphDetailPage(
        connection.id(),
        GraphDetailTargetType.CONNECTION,
        connectionTypeLabel(connection.kind()),
        connection.label(),
        connectionEndpoints(graph, connection),
        connection.state(),
        connection.health(),
        sections,
        "Blocks",
        links);
  }

  private static List<GraphDetailField> connectionFields(
      NetworkGraph graph, GraphConnection connection) {
    List<GraphDetailField> fields = new ArrayList<>();
    fields.add(new GraphDetailField("Id", connection.id()));
    fields.add(new GraphDetailField("From", nodeLabel(graph, connection.from())));
    fields.add(new GraphDetailField("To", nodeLabel(graph, connection.to())));
    fields.add(new GraphDetailField("Protocol", connection.protocol()));
    fields.add(new GraphDetailField("Direction", connection.direction().wireValue()));
    fields.add(new GraphDetailField("State", connection.state().wireValue()));
    fields.add(new GraphDetailField("Health", connection.health().wireValue()));
    connection
        .generation()
        .ifPresent(value -> fields.add(new GraphDetailField("Generation", Long.toString(value))));
    return fields;
  }

  private static List<GraphDetailField> attributeFields(List<GraphAttribute> attributes) {
    List<GraphDetailField> fields = new ArrayList<>();
    for (GraphAttribute attribute : attributes) {
      fields.add(new GraphDetailField(humanLabel(attribute.name()), attribute.value()));
    }
    return fields;
  }

  private static List<GraphDetailField> quotaFields(GraphQuota quota) {
    List<GraphDetailField> fields = new ArrayList<>();
    fields.add(new GraphDetailField("Source", quota.source()));
    for (GraphQuotaMetric metric : quota.metrics()) {
      fields.add(
          new GraphDetailField(
              METRIC_LABELS.getOrDefault(metric.name(), humanLabel(metric.name())),
              metric.used() + " / " + metric.limit()));
    }
    quota.error().ifPresent(error -> fields.add(new GraphDetailField("Quota error", error)));
    return fields;
  }

  private static GraphDetailLink connectionLink(NetworkGraph graph, GraphConnection connection) {
    return new GraphDetailLink(
        connection.id(),
        connectionTypeLabel(connection.kind()),
        connection.label(),
        connectionRelation(graph, connection));
  }

  private static GraphDetailLink nodeLink(GraphNode node) {
    if (node == null) {
      throw new IllegalArgumentException("connection references a missing node");
    }
    return new GraphDetailLink(
        node.id(), nodeKindLabel(node.kind()), node.label(), nodeSubtitle(node));
  }

  private static String nodeLabel(NetworkGraph graph, String nodeId) {
    GraphNode node = findNode(graph, nodeId);
    if (node == null) {
      throw new IllegalArgumentException("missing node: " + nodeId);
    }
    return node.label();
  }

  private static String connectionRelation(NetworkGraph graph, GraphConnection connection) {
    return connectionEndpoints(graph, connection)
        + SEPARATOR
        + connection.protocol()
        + SEPARATOR
        + connection.state().wireValue();
  }

  private static String connectionEndpoints(NetworkGraph graph, GraphConnection connection) {
    String arrow =
        connection.direction() == GraphDirection.BIDIRECTIONAL
            ? BIDIRECTIONAL_ARROW
            : FORWARD_ARROW;
    return nodeLabel(graph, connection.from()) + arrow + nodeLabel(graph, connection.to());
  }

  private static String nodeSubtitle(GraphNode node) {
    StringBuilder subtitle = new StringBuilder(node.state().wireValue());
    if (node.health() != EndpointHealth.UNKNOWN) {
      subtitle.append(SEPARATOR).append(node.health().wireValue());
    }
    node.generation().ifPresent(value -> subtitle.append(SEPARATOR).append("gen ").append(value));
    return subtitle.toString();
  }

  private static String nodeKindLabel(GraphNodeKind kind) {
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

  private static String connectionTypeLabel(GraphConnectionKind kind) {
    return "Connection" + SEPARATOR + kind.wireValue();
  }

  private static String humanLabel(String raw) {
    String spaced = raw.replace('_', ' ');
    StringBuilder result = new StringBuilder();
    for (int index = 0; index < spaced.length(); index++) {
      char current = spaced.charAt(index);
      if (Character.isUpperCase(current)
          && index > 0
          && Character.isLowerCase(spaced.charAt(index - 1))) {
        result.append(' ');
      }
      result.append(current);
    }
    String text = result.toString().toLowerCase(Locale.ROOT);
    if (text.isEmpty()) {
      return text;
    }
    return Character.toUpperCase(text.charAt(0)) + text.substring(1);
  }

  private static GraphNode findNode(NetworkGraph graph, String nodeId) {
    for (GraphNode node : graph.nodes()) {
      if (node.id().equals(nodeId)) {
        return node;
      }
    }
    return null;
  }

  private static GraphConnection findConnection(NetworkGraph graph, String connectionId) {
    for (GraphConnection connection : graph.connections()) {
      if (connection.id().equals(connectionId)) {
        return connection;
      }
    }
    return null;
  }

  private static String requireId(String id) {
    String value = Objects.requireNonNull(id, "targetId").strip();
    if (value.isEmpty()) {
      throw new IllegalArgumentException("targetId must not be blank");
    }
    return value;
  }
}
