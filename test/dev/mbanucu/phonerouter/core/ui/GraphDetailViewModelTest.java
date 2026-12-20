package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphAttribute;
import dev.mbanucu.phonerouter.core.graph.GraphConnection;
import dev.mbanucu.phonerouter.core.graph.GraphConnectionKind;
import dev.mbanucu.phonerouter.core.graph.GraphDirection;
import dev.mbanucu.phonerouter.core.graph.GraphNode;
import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.GraphQuota;
import dev.mbanucu.phonerouter.core.graph.GraphQuotaMetric;
import dev.mbanucu.phonerouter.core.graph.GraphState;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** JVM tests for tap detail pages of graph blocks and connection arrows. */
public final class GraphDetailViewModelTest {
  public static void main(String[] args) {
    serviceDetailListsFieldsAndConnections();
    connectionDetailShowsProtocolDirectionStateLinksAndQuota();
    unknownTargetReturnsEmptyAndInvalidInputFailsClosed();
    pageValidatesFields();
    System.out.println("PASS GraphDetailViewModelTest");
  }

  private static void serviceDetailListsFieldsAndConnections() {
    GraphDetailViewModel viewModel = new GraphDetailViewModel();

    GraphDetailPage page = viewModel.detail(sampleGraph(), "service:herdr").orElseThrow();

    assertEquals("service:herdr", page.targetId());
    assertEquals(GraphDetailTargetType.NODE, page.targetType());
    assertEquals("Service", page.typeLabel());
    assertEquals("herdr", page.title());
    assertEquals("active \u00b7 healthy \u00b7 gen 3", page.subtitle());
    assertEquals(GraphState.ACTIVE, page.state());
    assertEquals(EndpointHealth.HEALTHY, page.health());

    GraphDetailSection status = section(page, "Status");
    assertEquals("service:herdr", field(status, "Id"));
    assertEquals("active", field(status, "State"));
    assertEquals("healthy", field(status, "Health"));
    assertEquals("3", field(status, "Generation"));

    GraphDetailSection details = section(page, "Details");
    assertEquals("/herdr", field(details, "Public path"));
    assertEquals("http://127.0.0.1:7684", field(details, "Origin"));
    assertEquals("127.0.0.1:7681", field(details, "Upstream"));
    assertEquals("website", field(details, "Protocol"));

    assertEquals("Connections", page.linksTitle());
    assertEquals(2, page.links().size());
    GraphDetailLink resolve = page.links().get(0);
    assertEquals("conn:resolve:herdr", resolve.targetId());
    assertEquals("Connection \u00b7 resolve", resolve.typeLabel());
    assertEquals("lookup", resolve.title());
    assertEquals("phone directory \u2192 herdr \u00b7 http \u00b7 active", resolve.subtitle());
    GraphDetailLink publish = page.links().get(1);
    assertEquals("conn:publish:herdr", publish.targetId());
    assertEquals("laptop \u2192 herdr \u00b7 http \u00b7 active", publish.subtitle());
  }

  private static void connectionDetailShowsProtocolDirectionStateLinksAndQuota() {
    GraphDetailViewModel viewModel = new GraphDetailViewModel();

    GraphDetailPage page =
        viewModel.detail(sampleGraph(), "conn:tunnel:herdr:3").orElseThrow();

    assertEquals("conn:tunnel:herdr:3", page.targetId());
    assertEquals(GraphDetailTargetType.CONNECTION, page.targetType());
    assertEquals("Connection \u00b7 tunnel", page.typeLabel());
    assertEquals("tunnel endpoint", page.title());
    assertEquals("generation 3 \u2192 ngrok-direct", page.subtitle());
    assertEquals(GraphState.ACTIVE, page.state());
    assertEquals(EndpointHealth.HEALTHY, page.health());

    GraphDetailSection connection = section(page, "Connection");
    assertEquals("conn:tunnel:herdr:3", field(connection, "Id"));
    assertEquals("generation 3", field(connection, "From"));
    assertEquals("ngrok-direct", field(connection, "To"));
    assertEquals("https", field(connection, "Protocol"));
    assertEquals("forward", field(connection, "Direction"));
    assertEquals("active", field(connection, "State"));
    assertEquals("healthy", field(connection, "Health"));
    assertEquals("3", field(connection, "Generation"));

    GraphDetailSection details = section(page, "Details");
    assertEquals("https://abc.ngrok.app", field(details, "Endpoint"));
    assertEquals("supervised", field(details, "Tunnel owner"));

    GraphDetailSection quota = section(page, "Quota");
    assertEquals("oauth", field(quota, "Source"));
    assertEquals("10 / 20000", field(quota, "HTTP requests"));
    assertEquals("2048 / 1000000", field(quota, "Bytes out"));
    assertEquals("rate limited", field(quota, "Quota error"));

    assertEquals("Blocks", page.linksTitle());
    assertEquals(2, page.links().size());
    assertEquals("lease:herdr:3", page.links().get(0).targetId());
    assertEquals("Lease", page.links().get(0).typeLabel());
    assertEquals("generation 3", page.links().get(0).title());
    assertEquals("active \u00b7 healthy \u00b7 gen 3", page.links().get(0).subtitle());
    assertEquals("provider:ngrok-direct", page.links().get(1).targetId());
    assertEquals("Provider", page.links().get(1).typeLabel());
    assertEquals("ngrok-direct", page.links().get(1).title());
  }

  private static void unknownTargetReturnsEmptyAndInvalidInputFailsClosed() {
    GraphDetailViewModel viewModel = new GraphDetailViewModel();
    NetworkGraph graph = sampleGraph();

    assertEquals(Optional.empty(), viewModel.detail(graph, "service:missing"));
    assertEquals(Optional.empty(), viewModel.detail(graph, "conn:missing"));
    assertThrows(NullPointerException.class, () -> viewModel.detail(null, "service:herdr"));
    assertThrows(NullPointerException.class, () -> viewModel.detail(graph, null));
    assertThrows(IllegalArgumentException.class, () -> viewModel.detail(graph, " "));
  }

  private static void pageValidatesFields() {
    GraphDetailField field = new GraphDetailField("State", "active");
    assertEquals("State", field.label());
    assertThrows(IllegalArgumentException.class, () -> new GraphDetailField("", "active"));
    assertThrows(IllegalArgumentException.class, () -> new GraphDetailField("State", " "));
    assertThrows(IllegalArgumentException.class, () -> new GraphDetailSection(" ", List.of()));

    GraphDetailLink link = new GraphDetailLink("node:x", "Service", "x", "active");
    assertEquals("node:x", link.targetId());
    assertThrows(
        IllegalArgumentException.class, () -> new GraphDetailLink(" ", "Service", "x", "active"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new GraphDetailLink("node:x", " ", "x", "active"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new GraphDetailLink("node:x", "Service", " ", "active"));
    assertThrows(
        NullPointerException.class,
        () -> new GraphDetailLink("node:x", "Service", "x", null));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphDetailPage(
                "service:x",
                GraphDetailTargetType.NODE,
                "Service",
                " ",
                "active",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                List.of(),
                "Connections",
                List.of()));
  }

  private static NetworkGraph sampleGraph() {
    GraphNode device =
        new GraphNode(
            "device:phone",
            GraphNodeKind.DEVICE,
            "phone directory",
            GraphState.ACTIVE,
            EndpointHealth.UNKNOWN,
            OptionalLong.empty(),
            List.of(new GraphAttribute("role", "directory")));
    GraphNode gadget =
        new GraphNode(
            "gadget:laptop",
            GraphNodeKind.GADGET,
            "laptop",
            GraphState.CONNECTED,
            EndpointHealth.UNKNOWN,
            OptionalLong.empty(),
            List.of(new GraphAttribute("host", "nixos")));
    GraphNode service =
        new GraphNode(
            "service:herdr",
            GraphNodeKind.SERVICE,
            "herdr",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of(
                new GraphAttribute("publicPath", "/herdr"),
                new GraphAttribute("origin", "http://127.0.0.1:7684"),
                new GraphAttribute("upstream", "127.0.0.1:7681"),
                new GraphAttribute("protocol", "website")));
    GraphNode lease =
        new GraphNode(
            "lease:herdr:3",
            GraphNodeKind.LEASE,
            "generation 3",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of(new GraphAttribute("endpoint", "https://abc.ngrok.app")));
    GraphNode provider =
        new GraphNode(
            "provider:ngrok-direct",
            GraphNodeKind.PROVIDER,
            "ngrok-direct",
            GraphState.ACTIVE,
            EndpointHealth.UNKNOWN,
            OptionalLong.empty(),
            List.of());

    GraphConnection resolve =
        new GraphConnection(
            "conn:resolve:herdr",
            GraphConnectionKind.RESOLVE,
            "lookup",
            "device:phone",
            "service:herdr",
            "http",
            GraphDirection.FORWARD,
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of(new GraphAttribute("path", "/_resolve/herdr")),
            Optional.empty());
    GraphConnection publish =
        new GraphConnection(
            "conn:publish:herdr",
            GraphConnectionKind.PUBLISH,
            "published name",
            "gadget:laptop",
            "service:herdr",
            "http",
            GraphDirection.FORWARD,
            GraphState.ACTIVE,
            EndpointHealth.UNKNOWN,
            OptionalLong.of(3L),
            List.of(new GraphAttribute("origin", "http://127.0.0.1:7684")),
            Optional.empty());
    GraphQuota quota =
        new GraphQuota(
            "oauth",
            List.of(
                new GraphQuotaMetric("http_requests", 10L, 20_000L),
                new GraphQuotaMetric("bytes_out", 2048L, 1_000_000L)),
            Optional.of("rate limited"));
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
            List.of(
                new GraphAttribute("endpoint", "https://abc.ngrok.app"),
                new GraphAttribute("tunnelOwner", "supervised")),
            Optional.of(quota));

    return new NetworkGraph(
        1000L,
        List.of(device, gadget, service, lease, provider),
        List.of(resolve, publish, tunnel));
  }

  private static GraphDetailSection section(GraphDetailPage page, String title) {
    for (GraphDetailSection section : page.sections()) {
      if (section.title().equals(title)) {
        return section;
      }
    }
    throw new AssertionError("missing section: " + title);
  }

  private static String field(GraphDetailSection section, String label) {
    for (GraphDetailField field : section.fields()) {
      if (field.label().equals(label)) {
        return field.value();
      }
    }
    throw new AssertionError("missing field: " + label);
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
