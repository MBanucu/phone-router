package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.json.Json;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Complete directory network graph: blocks and communication arrows at one moment in time. */
public record NetworkGraph(
    long generatedAt, List<GraphNode> nodes, List<GraphConnection> connections) {

  public NetworkGraph {
    if (generatedAt < 0) {
      throw new IllegalArgumentException("generatedAt must not be negative: " + generatedAt);
    }
    GraphValidation.require(nodes, "nodes");
    GraphValidation.require(connections, "connections");
    HashSet<String> nodeIds = new HashSet<>();
    for (GraphNode node : nodes) {
      GraphValidation.require(node, "node");
      if (!nodeIds.add(node.id())) {
        throw new IllegalArgumentException("duplicate node id: " + node.id());
      }
    }
    HashSet<String> connectionIds = new HashSet<>();
    for (GraphConnection connection : connections) {
      GraphValidation.require(connection, "connection");
      if (!connectionIds.add(connection.id())) {
        throw new IllegalArgumentException("duplicate connection id: " + connection.id());
      }
      if (!nodeIds.contains(connection.from()) || !nodeIds.contains(connection.to())) {
        throw new IllegalArgumentException(
            "connection " + connection.id() + " references a missing node");
      }
    }
    nodes = List.copyOf(nodes);
    connections = List.copyOf(connections);
  }

  /** True when both graphs have the same blocks and arrows, ignoring generatedAt. */
  public boolean hasSameContent(NetworkGraph other) {
    if (other == null) {
      throw new IllegalArgumentException("other graph must not be null");
    }
    return nodes.equals(other.nodes) && connections.equals(other.connections);
  }

  /** Empty graph used before the directory publishes a snapshot or after it stops. */
  public static NetworkGraph empty() {
    return new NetworkGraph(0L, List.of(), List.of());
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("generatedAt", generatedAt);
    fields.put("nodes", nodes.stream().map(GraphNode::toFields).toList());
    fields.put("connections", connections.stream().map(GraphConnection::toFields).toList());
    return Json.stringify(fields);
  }
}
