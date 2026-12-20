package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** JVM tests for the directory network graph model and its quota mapping. */
public final class NetworkGraphModelTest {
  public static void main(String[] args) {
    enumsUseWireValues();
    nodeValidatesFields();
    connectionValidatesFields();
    networkGraphRejectsBrokenReferencesAndSerializesJson();
    hasSameContentIgnoresGeneratedAt();
    quotaMapsNgrokMeterLocalAndAccount();
    emptyGraphHasNoNodesOrConnections();
    System.out.println("PASS NetworkGraphModelTest");
  }

  private static void enumsUseWireValues() {
    assertEquals("device", GraphNodeKind.DEVICE.wireValue());
    assertEquals("process", GraphNodeKind.PROCESS.wireValue());
    assertEquals("agent", GraphConnectionKind.AGENT.wireValue());
    assertEquals("publish", GraphConnectionKind.PUBLISH.wireValue());
    assertEquals("bidirectional", GraphDirection.BIDIRECTIONAL.wireValue());
    assertEquals("connected", GraphState.CONNECTED.wireValue());
    assertEquals(GraphNodeKind.PROVIDER, GraphNodeKind.fromWire("provider"));
    assertEquals(GraphConnectionKind.TUNNEL, GraphConnectionKind.fromWire("tunnel"));
    assertEquals(GraphDirection.FORWARD, GraphDirection.fromWire("forward"));
    assertEquals(GraphState.EXPIRED, GraphState.fromWire("expired"));
    assertThrows(IllegalArgumentException.class, () -> GraphNodeKind.fromWire("unknown"));
    assertThrows(IllegalArgumentException.class, () -> GraphConnectionKind.fromWire("unknown"));
    assertThrows(IllegalArgumentException.class, () -> GraphDirection.fromWire("unknown"));
    assertThrows(IllegalArgumentException.class, () -> GraphState.fromWire("bogus"));
  }

  private static void nodeValidatesFields() {
    GraphNode node =
        new GraphNode(
            "service:herdr",
            GraphNodeKind.SERVICE,
            "herdr",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of(new GraphAttribute("publicPath", "/herdr")));

    assertEquals("service:herdr", node.id());
    assertEquals(3L, node.generation().orElseThrow());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphNode(
                " ",
                GraphNodeKind.SERVICE,
                "herdr",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphNode(
                "service:herdr",
                GraphNodeKind.SERVICE,
                " ",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphNode(
                "service:herdr",
                null,
                "herdr",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphNode(
                "service:herdr",
                GraphNodeKind.SERVICE,
                "herdr",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.of(-1L),
                List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphNode(
                "service:herdr",
                GraphNodeKind.SERVICE,
                "herdr",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                List.of(new GraphAttribute("a", "1"), new GraphAttribute("a", "2"))));
    assertThrows(IllegalArgumentException.class, () -> new GraphAttribute(" ", "value"));
    assertThrows(IllegalArgumentException.class, () -> new GraphAttribute("name", " "));
  }

  private static void connectionValidatesFields() {
    GraphConnection connection =
        new GraphConnection(
            "conn:agent:laptop",
            GraphConnectionKind.AGENT,
            "agent control",
            "gadget:laptop",
            "device:phone",
            "wss",
            GraphDirection.BIDIRECTIONAL,
            GraphState.CONNECTED,
            EndpointHealth.UNKNOWN,
            OptionalLong.empty(),
            List.of(),
            Optional.empty());

    assertEquals("gadget:laptop", connection.from());
    assertEquals("device:phone", connection.to());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphConnection(
                "conn:self",
                GraphConnectionKind.AGENT,
                "agent control",
                "device:phone",
                "device:phone",
                "wss",
                GraphDirection.FORWARD,
                GraphState.ACTIVE));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphConnection(
                "conn:blank",
                GraphConnectionKind.TUNNEL,
                "tunnel",
                "lease:herdr:3",
                "provider:ngrok-direct",
                " ",
                GraphDirection.FORWARD,
                GraphState.ACTIVE));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphConnection(
                "conn:missing-protocol",
                GraphConnectionKind.TUNNEL,
                "tunnel",
                "lease:herdr:3",
                "provider:ngrok-direct",
                "https",
                GraphDirection.FORWARD,
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                List.of(new GraphAttribute("x", "1"), new GraphAttribute("x", "2")),
                Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphConnection(
                "conn:quota",
                GraphConnectionKind.TUNNEL,
                "tunnel",
                "lease:herdr:3",
                "provider:ngrok-direct",
                "https",
                GraphDirection.FORWARD,
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                List.of(),
                null));
  }

  private static void networkGraphRejectsBrokenReferencesAndSerializesJson() {
    GraphNode directory =
        new GraphNode("device:phone", GraphNodeKind.DEVICE, "phone directory", GraphState.ACTIVE);
    GraphNode gadget =
        new GraphNode("gadget:laptop", GraphNodeKind.GADGET, "laptop", GraphState.CONNECTED);
    GraphConnection agent =
        new GraphConnection(
            "conn:agent:laptop",
            GraphConnectionKind.AGENT,
            "agent control",
            "gadget:laptop",
            "device:phone",
            "wss",
            GraphDirection.BIDIRECTIONAL,
            GraphState.CONNECTED);
    GraphQuota quota =
        new GraphQuota(
            "oauth",
            List.of(new GraphQuotaMetric("http_requests", 10L, 20_000L)),
            Optional.empty());
    GraphConnection tunnel =
        new GraphConnection(
            "conn:tunnel:herdr:3",
            GraphConnectionKind.TUNNEL,
            "tunnel endpoint",
            "lease:herdr:3",
            "provider:ngrok-direct",
            "https",
            GraphDirection.FORWARD,
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of(new GraphAttribute("endpoint", "https://x.ngrok.app")),
            Optional.of(quota));
    GraphNode lease =
        new GraphNode(
            "lease:herdr:3",
            GraphNodeKind.LEASE,
            "generation 3",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of());
    GraphNode provider =
        new GraphNode(
            "provider:ngrok-direct", GraphNodeKind.PROVIDER, "ngrok-direct", GraphState.ACTIVE);
    NetworkGraph graph =
        new NetworkGraph(
            1_000L, List.of(directory, gadget, lease, provider), List.of(agent, tunnel));

    JsonObject json = JsonObject.parse(graph.toJson());
    assertEquals(1_000L, json.requireLong("generatedAt"));
    List<JsonObject> nodes = json.requireObjectList("nodes");
    assertEquals(4, nodes.size());
    JsonObject directoryJson = nodes.get(0);
    assertEquals("device:phone", directoryJson.requireString("id"));
    assertEquals("device", directoryJson.requireString("kind"));
    assertEquals("phone directory", directoryJson.requireString("label"));
    assertEquals("active", directoryJson.requireString("state"));
    assertEquals("unknown", directoryJson.requireString("health"));
    assertEquals(true, directoryJson.optionalLong("generation").isEmpty());
    assertEquals(0, directoryJson.requireObjectList("attributes").size());
    JsonObject leaseJson = nodes.get(2);
    assertEquals(3L, leaseJson.requireLong("generation"));

    List<JsonObject> connections = json.requireObjectList("connections");
    assertEquals(2, connections.size());
    JsonObject agentJson = connections.get(0);
    assertEquals("agent", agentJson.requireString("kind"));
    assertEquals("gadget:laptop", agentJson.requireString("from"));
    assertEquals("device:phone", agentJson.requireString("to"));
    assertEquals("wss", agentJson.requireString("protocol"));
    assertEquals("bidirectional", agentJson.requireString("direction"));
    assertEquals("connected", agentJson.requireString("state"));
    assertEquals(true, agentJson.optionalObject("quota").isEmpty());
    JsonObject tunnelJson = connections.get(1);
    assertEquals(3L, tunnelJson.requireLong("generation"));
    JsonObject quotaJson = JsonObject.of(tunnelJson.optionalObject("quota"));
    assertEquals("oauth", quotaJson.requireString("source"));
    assertEquals(10L, quotaJson.requireObjectList("metrics").get(0).requireLong("used"));
    assertEquals(20_000L, quotaJson.requireObjectList("metrics").get(0).requireLong("limit"));
    assertEquals(
        "https://x.ngrok.app",
        tunnelJson.requireObjectList("attributes").get(0).requireString("value"));

    assertThrows(IllegalArgumentException.class, () -> new NetworkGraph(-1L, List.of(), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new NetworkGraph(0L, List.of(directory, directory), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new NetworkGraph(
                0L,
                List.of(directory),
                List.of(
                    new GraphConnection(
                        "conn:bad",
                        GraphConnectionKind.AGENT,
                        "agent control",
                        "gadget:missing",
                        "device:phone",
                        "wss",
                        GraphDirection.BIDIRECTIONAL,
                        GraphState.CONNECTED))));
    assertThrows(
        IllegalArgumentException.class,
        () -> new NetworkGraph(0L, List.of(directory), List.of(agent, agent)));
  }

  private static void hasSameContentIgnoresGeneratedAt() {
    GraphNode directory =
        new GraphNode("device:phone", GraphNodeKind.DEVICE, "phone directory", GraphState.ACTIVE);
    GraphConnection resolve =
        new GraphConnection(
            "conn:resolve:herdr",
            GraphConnectionKind.RESOLVE,
            "lookup",
            "device:phone",
            "service:herdr",
            "http",
            GraphDirection.FORWARD,
            GraphState.ACTIVE);
    GraphNode service =
        new GraphNode("service:herdr", GraphNodeKind.SERVICE, "herdr", GraphState.ACTIVE);
    NetworkGraph first = new NetworkGraph(1_000L, List.of(directory, service), List.of(resolve));
    NetworkGraph laterTimestamp =
        new NetworkGraph(2_000L, List.of(directory, service), List.of(resolve));
    NetworkGraph changedState =
        new NetworkGraph(
            1_000L,
            List.of(
                directory,
                new GraphNode("service:herdr", GraphNodeKind.SERVICE, "herdr", GraphState.IDLE)),
            List.of(resolve));
    NetworkGraph changedConnection =
        new NetworkGraph(
            1_000L,
            List.of(directory, service),
            List.of(
                new GraphConnection(
                    "conn:resolve:herdr",
                    GraphConnectionKind.RESOLVE,
                    "lookup",
                    "device:phone",
                    "service:herdr",
                    "http",
                    GraphDirection.FORWARD,
                    GraphState.IDLE)));

    assertEquals(true, first.hasSameContent(laterTimestamp));
    assertEquals(false, first.hasSameContent(changedState));
    assertEquals(false, first.hasSameContent(changedConnection));
    assertThrows(IllegalArgumentException.class, () -> first.hasSameContent(null));
  }

  private static void quotaMapsNgrokMeterLocalAndAccount() {
    NgrokQuotaMeter local =
        new NgrokQuotaMeter(
            new NgrokQuotaSnapshot(10L, 20L),
            Optional.empty(),
            Optional.empty(),
            NgrokQuotaMeter.Source.LOCAL_NO_TOKEN,
            Optional.of("fetch failed"));
    GraphQuota localQuota = GraphQuota.fromNgrokMeter(local);
    assertEquals("local_no_token", localQuota.source());
    assertEquals(2, localQuota.metrics().size());
    assertEquals(new GraphQuotaMetric("http_requests", 10L, 20_000L), localQuota.metrics().get(0));
    assertEquals(
        new GraphQuotaMetric("bytes_out", 20L, 1_000_000_000L), localQuota.metrics().get(1));
    assertEquals(Optional.of("fetch failed"), localQuota.error());

    NgrokQuotaMeter account =
        NgrokQuotaMeter.account(
            new NgrokAccountUsage(10L, 20_000L, 30L, 1_000L, 4L, 5_000L),
            1_234L,
            NgrokQuotaMeter.Source.OAUTH);
    GraphQuota accountQuota = GraphQuota.fromNgrokMeter(account);
    assertEquals("oauth", accountQuota.source());
    assertEquals(3, accountQuota.metrics().size());
    assertEquals(
        new GraphQuotaMetric("http_requests", 10L, 20_000L), accountQuota.metrics().get(0));
    assertEquals(new GraphQuotaMetric("bytes_out", 30L, 1_000L), accountQuota.metrics().get(1));
    assertEquals(
        new GraphQuotaMetric("tcp_connections", 4L, 5_000L), accountQuota.metrics().get(2));
    assertEquals(Optional.empty(), accountQuota.error());

    assertThrows(
        IllegalArgumentException.class,
        () -> new GraphQuota(" ", List.of(new GraphQuotaMetric("x", 1L, 2L)), Optional.empty()));
    assertThrows(
        IllegalArgumentException.class, () -> new GraphQuota("oauth", List.of(), Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphQuota("oauth", List.of(new GraphQuotaMetric("x", -1L, 2L)), Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphQuota("oauth", List.of(new GraphQuotaMetric("x", 1L, 0L)), Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphQuota("oauth", List.of(new GraphQuotaMetric("x", 1L, 2L)), Optional.of(" ")));

    JsonObject parsed = JsonObject.parse(localQuota.toJson());
    assertEquals("local_no_token", parsed.requireString("source"));
    assertEquals("fetch failed", parsed.requireString("error"));
  }

  private static void emptyGraphHasNoNodesOrConnections() {
    NetworkGraph empty = NetworkGraph.empty();

    assertEquals(0L, empty.generatedAt());
    assertEquals(0, empty.nodes().size());
    assertEquals(0, empty.connections().size());
  }

  private static void assertThrows(Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but got " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
