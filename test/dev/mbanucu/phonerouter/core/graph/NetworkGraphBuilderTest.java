package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.PublishedName;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/** JVM tests for assembling the directory network graph from directory facts. */
public final class NetworkGraphBuilderTest {
  private static final long NOW = 1_766_000_000_000L;
  private static final long EXPIRES = NOW + 600_000L;
  private static final long LEASE_EXPIRES = NOW + 300_000L;
  private static final String SSH_FINGERPRINT =
      "SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso";

  public static void main(String[] args) {
    buildsGraphFromDirectoryFacts();
    marksDisconnectedGadgetsAndExpiredEndpoints();
    showsPhoneSshServiceBlocksAndSshProtocolArrows();
    keepsLegacySshTermuxDistinctFromDirectorySshService();
    emptyDirectoryHasOnlyPhoneDevice();
    rejectsNullInputsAndInvalidTime();
    System.out.println("PASS NetworkGraphBuilderTest");
  }

  private static void buildsGraphFromDirectoryFacts() {
    GraphQuota quota =
        new GraphQuota(
            "oauth",
            List.of(new GraphQuotaMetric("http_requests", 10L, 20_000L)),
            Optional.empty());
    NetworkGraphInputs inputs =
        new NetworkGraphInputs(
            List.of(route("herdr", TunnelProvider.CLOUDFLARE_QUICK)),
            List.of(endpoint("herdr", "nixos-laptop", TunnelProvider.NGROK_DIRECT, 3L, true)),
            List.of(new Gadget("nixos-laptop", Provider.NIXOS, Optional.of("hash"))),
            List.of(
                new PublishedName("site.dir", "127.0.0.1:8080", "nixos-laptop", 2L, EXPIRES, NOW)),
            List.of(managed("phone-app", 8080)),
            List.of(
                new ProviderObservation(
                    TunnelProvider.NGROK_DIRECT,
                    Optional.of(ngrokCapabilities()),
                    EndpointHealth.HEALTHY)),
            List.of(new GadgetPresence("nixos-laptop", true, OptionalLong.of(900L))),
            Optional.of(quota));

    NetworkGraph graph = new NetworkGraphBuilder().build(inputs, NOW);

    assertEquals(NOW, graph.generatedAt());
    GraphNode directory = node(graph, "device:phone");
    assertEquals(GraphNodeKind.DEVICE, directory.kind());
    assertEquals("phone directory", directory.label());
    assertEquals(GraphState.ACTIVE, directory.state());

    GraphNode gadget = node(graph, "gadget:nixos-laptop");
    assertEquals(GraphNodeKind.GADGET, gadget.kind());
    assertEquals(GraphState.CONNECTED, gadget.state());
    assertEquals("nixos", attribute(gadget, "host"));
    assertEquals("active", attribute(gadget, "token"));

    GraphNode route = node(graph, "route:herdr");
    assertEquals(GraphNodeKind.ROUTE, route.kind());
    assertEquals(GraphState.ACTIVE, route.state());
    assertEquals(EndpointHealth.HEALTHY, route.health());
    assertEquals(3L, route.generation().orElseThrow());
    assertEquals("/herdr", attribute(route, "publicPath"));

    GraphNode service = node(graph, "service:herdr");
    assertEquals(GraphNodeKind.SERVICE, service.kind());
    assertEquals(GraphState.ACTIVE, service.state());
    assertEquals(EndpointHealth.HEALTHY, service.health());
    assertEquals(3L, service.generation().orElseThrow());

    GraphNode lease = node(graph, "lease:herdr:3");
    assertEquals(GraphNodeKind.LEASE, lease.kind());
    assertEquals(GraphState.ACTIVE, lease.state());
    assertEquals(3L, lease.generation().orElseThrow());
    assertEquals("https://x.ngrok.app", attribute(lease, "endpoint"));
    assertEquals("0", attribute(lease, "candidates"));

    GraphNode ngrok = node(graph, "provider:ngrok-direct");
    assertEquals(GraphNodeKind.PROVIDER, ngrok.kind());
    assertEquals(GraphState.ACTIVE, ngrok.state());
    assertEquals(EndpointHealth.HEALTHY, ngrok.health());
    assertEquals("http,tcp", attribute(ngrok, "protocols"));
    assertEquals("3600", attribute(ngrok, "lifetimeSeconds"));
    assertEquals("free plan quota", attribute(ngrok, "quotaNotes"));
    GraphNode cloudflare = node(graph, "provider:cloudflare-quick");
    assertEquals(GraphState.IDLE, cloudflare.state());
    assertEquals(EndpointHealth.UNKNOWN, cloudflare.health());

    GraphNode process = node(graph, "process:herdr");
    assertEquals(GraphNodeKind.PROCESS, process.kind());
    assertEquals("http://127.0.0.1:7684", process.label());
    assertEquals("false", attribute(process, "managed"));
    GraphNode managedProcess = node(graph, "process:phone-app");
    assertEquals("127.0.0.1:8080", managedProcess.label());
    assertEquals("true", attribute(managedProcess, "managed"));
    assertEquals("8080", attribute(managedProcess, "localPort"));

    GraphNode publishedService = node(graph, "service:site.dir");
    assertEquals("127.0.0.1:8080", attribute(publishedService, "origin"));

    GraphConnection agent = connection(graph, "conn:agent:nixos-laptop");
    assertEquals(GraphConnectionKind.AGENT, agent.kind());
    assertEquals("gadget:nixos-laptop", agent.from());
    assertEquals("device:phone", agent.to());
    assertEquals("wss", agent.protocol());
    assertEquals(GraphDirection.BIDIRECTIONAL, agent.direction());
    assertEquals(GraphState.CONNECTED, agent.state());
    assertEquals("900", attribute(agent, "lastSeenAt"));

    GraphConnection resolve = connection(graph, "conn:resolve:herdr");
    assertEquals(GraphConnectionKind.RESOLVE, resolve.kind());
    assertEquals("device:phone", resolve.from());
    assertEquals("service:herdr", resolve.to());
    assertEquals("http", resolve.protocol());
    assertEquals(GraphDirection.FORWARD, resolve.direction());
    assertEquals(GraphState.ACTIVE, resolve.state());
    assertEquals(EndpointHealth.HEALTHY, resolve.health());
    assertEquals(3L, resolve.generation().orElseThrow());
    assertEquals("/_resolve/herdr", attribute(resolve, "path"));

    GraphConnection routeEdge = connection(graph, "conn:route:herdr");
    assertEquals(GraphConnectionKind.ROUTE, routeEdge.kind());
    assertEquals("route:herdr", routeEdge.from());
    assertEquals("service:herdr", routeEdge.to());
    assertEquals("http-api", routeEdge.protocol());
    assertEquals("/herdr", attribute(routeEdge, "publicPath"));

    GraphConnection leaseEdge = connection(graph, "conn:lease:herdr");
    assertEquals(GraphConnectionKind.LEASE, leaseEdge.kind());
    assertEquals("service:herdr", leaseEdge.from());
    assertEquals("lease:herdr:3", leaseEdge.to());
    assertEquals("https", leaseEdge.protocol());
    assertEquals(3L, leaseEdge.generation().orElseThrow());
    assertEquals(EndpointHealth.HEALTHY, leaseEdge.health());

    GraphConnection tunnel = connection(graph, "conn:tunnel:herdr:3");
    assertEquals(GraphConnectionKind.TUNNEL, tunnel.kind());
    assertEquals("lease:herdr:3", tunnel.from());
    assertEquals("provider:ngrok-direct", tunnel.to());
    assertEquals("https", tunnel.protocol());
    assertEquals(3L, tunnel.generation().orElseThrow());
    assertEquals(Optional.of(quota), tunnel.quota());

    GraphConnection upstream = connection(graph, "conn:upstream:herdr");
    assertEquals(GraphConnectionKind.UPSTREAM, upstream.kind());
    assertEquals("service:herdr", upstream.from());
    assertEquals("process:herdr", upstream.to());
    assertEquals("http", upstream.protocol());
    assertEquals("http://127.0.0.1:7684", attribute(upstream, "upstream"));

    GraphConnection managedUpstream = connection(graph, "conn:upstream:phone-app");
    assertEquals("http", managedUpstream.protocol());
    assertEquals(GraphState.IDLE, managedUpstream.state());

    GraphConnection publish = connection(graph, "conn:publish:site.dir");
    assertEquals(GraphConnectionKind.PUBLISH, publish.kind());
    assertEquals("gadget:nixos-laptop", publish.from());
    assertEquals("service:site.dir", publish.to());
    assertEquals("http", publish.protocol());
    assertEquals(GraphState.ACTIVE, publish.state());
    assertEquals(2L, publish.generation().orElseThrow());
    assertEquals("127.0.0.1:8080", attribute(publish, "origin"));

    assertEquals(new NetworkGraphBuilder().build(inputs, NOW).toJson(), graph.toJson());
  }

  private static void marksDisconnectedGadgetsAndExpiredEndpoints() {
    NetworkGraphInputs inputs =
        new NetworkGraphInputs(
            List.of(route("herdr", TunnelProvider.CLOUDFLARE_QUICK)),
            List.of(endpoint("herdr", "nixos-laptop", TunnelProvider.CLOUDFLARE_QUICK, 4L, false)),
            List.of(new Gadget("nixos-laptop", Provider.NIXOS, Optional.empty())),
            List.of(),
            List.of(),
            List.of(),
            List.of(new GadgetPresence("nixos-laptop", false, OptionalLong.empty())),
            Optional.empty());

    NetworkGraph graph = new NetworkGraphBuilder().build(inputs, NOW);

    assertEquals(GraphState.DISCONNECTED, node(graph, "gadget:nixos-laptop").state());
    assertEquals("none", attribute(node(graph, "gadget:nixos-laptop"), "token"));
    assertEquals(GraphState.EXPIRED, node(graph, "service:herdr").state());
    assertEquals(GraphState.EXPIRED, node(graph, "lease:herdr:4").state());
    assertEquals(GraphState.IDLE, node(graph, "process:herdr").state());
    assertEquals(GraphState.DISCONNECTED, connection(graph, "conn:agent:nixos-laptop").state());
    assertEquals(GraphState.EXPIRED, connection(graph, "conn:resolve:herdr").state());
    assertEquals(GraphState.EXPIRED, connection(graph, "conn:lease:herdr").state());
    assertEquals(GraphState.EXPIRED, connection(graph, "conn:tunnel:herdr:4").state());
    assertEquals(GraphState.IDLE, connection(graph, "conn:upstream:herdr").state());
    assertEquals(EndpointHealth.UNHEALTHY, connection(graph, "conn:resolve:herdr").health());
  }

  private static void showsPhoneSshServiceBlocksAndSshProtocolArrows() {
    NetworkGraphInputs inputs =
        new NetworkGraphInputs(
            List.of(sshRoute("ssh.dir")),
            List.of(tcpEndpoint("ssh.dir", "phone-herdr", TunnelProvider.PINGGY, 2L, true)),
            List.of(new Gadget("phone-herdr", Provider.TERMUX, Optional.of("gadget-secret-hash"))),
            List.of(
                new PublishedName("ssh.dir", "127.0.0.1:8022", "phone-herdr", 5L, EXPIRES, NOW)),
            List.of(),
            List.of(),
            List.of(new GadgetPresence("phone-herdr", true, OptionalLong.of(900L))),
            Optional.empty());

    NetworkGraph graph = new NetworkGraphBuilder().build(inputs, NOW);

    GraphNode publisher = node(graph, "gadget:phone-herdr");
    assertEquals(GraphNodeKind.GADGET, publisher.kind());
    assertEquals(GraphState.CONNECTED, publisher.state());

    GraphNode service = node(graph, "service:ssh.dir");
    assertEquals(GraphNodeKind.SERVICE, service.kind());
    assertEquals(GraphState.ACTIVE, service.state());
    assertEquals(EndpointHealth.HEALTHY, service.health());
    assertEquals(2L, service.generation().orElseThrow());
    assertEquals("127.0.0.1:8022", attribute(service, "origin"));
    assertEquals("ssh", attribute(service, "protocol"));
    assertEquals(SSH_FINGERPRINT, attribute(service, "hostKeyFingerprint"));

    GraphNode lease = node(graph, "lease:ssh.dir:2");
    assertEquals(GraphNodeKind.LEASE, lease.kind());
    assertEquals("tcp://pinggy.example:2222", attribute(lease, "endpoint"));
    assertEquals(2L, lease.generation().orElseThrow());

    assertEquals(GraphNodeKind.PROVIDER, node(graph, "provider:pinggy").kind());

    GraphNode sshd = node(graph, "process:ssh.dir");
    assertEquals(GraphNodeKind.PROCESS, sshd.kind());
    assertEquals("sshd", sshd.label());
    assertEquals(GraphState.ACTIVE, sshd.state());
    assertEquals(EndpointHealth.HEALTHY, sshd.health());
    assertEquals(2L, sshd.generation().orElseThrow());
    assertEquals("ssh.dir", attribute(sshd, "service"));
    assertEquals("127.0.0.1:8022", attribute(sshd, "address"));
    assertEquals(SSH_FINGERPRINT, attribute(sshd, "hostKeyFingerprint"));

    GraphConnection routeEdge = connection(graph, "conn:route:ssh.dir");
    assertEquals(GraphConnectionKind.ROUTE, routeEdge.kind());
    assertEquals("ssh", routeEdge.protocol());
    assertEquals(GraphState.ACTIVE, routeEdge.state());

    GraphConnection resolve = connection(graph, "conn:resolve:ssh.dir");
    assertEquals(GraphConnectionKind.RESOLVE, resolve.kind());
    assertEquals("ssh", resolve.protocol());
    assertEquals(GraphState.ACTIVE, resolve.state());
    assertEquals(2L, resolve.generation().orElseThrow());

    GraphConnection leaseEdge = connection(graph, "conn:lease:ssh.dir");
    assertEquals(GraphConnectionKind.LEASE, leaseEdge.kind());
    assertEquals("tcp", leaseEdge.protocol());
    assertEquals(GraphState.ACTIVE, leaseEdge.state());
    assertEquals(EndpointHealth.HEALTHY, leaseEdge.health());
    assertEquals(2L, leaseEdge.generation().orElseThrow());

    GraphConnection tunnel = connection(graph, "conn:tunnel:ssh.dir:2");
    assertEquals(GraphConnectionKind.TUNNEL, tunnel.kind());
    assertEquals("tcp", tunnel.protocol());
    assertEquals(GraphState.ACTIVE, tunnel.state());
    assertEquals(2L, tunnel.generation().orElseThrow());

    GraphConnection upstream = connection(graph, "conn:upstream:ssh.dir");
    assertEquals(GraphConnectionKind.UPSTREAM, upstream.kind());
    assertEquals("ssh", upstream.protocol());
    assertEquals("127.0.0.1:8022", attribute(upstream, "upstream"));
    assertEquals(GraphState.ACTIVE, upstream.state());
    assertEquals(2L, upstream.generation().orElseThrow());

    GraphConnection publish = connection(graph, "conn:publish:ssh.dir");
    assertEquals(GraphConnectionKind.PUBLISH, publish.kind());
    assertEquals("gadget:phone-herdr", publish.from());
    assertEquals("service:ssh.dir", publish.to());
    assertEquals(5L, publish.generation().orElseThrow());
    assertEquals("127.0.0.1:8022", attribute(publish, "origin"));

    assertEquals(false, graph.toJson().contains("gadget-secret-hash"));
  }

  private static void keepsLegacySshTermuxDistinctFromDirectorySshService() {
    NetworkGraphInputs inputs =
        new NetworkGraphInputs(
            List.of(sshRoute("ssh-termux")),
            List.of(
                endpoint("ssh-termux", "phone-herdr", TunnelProvider.PINGGY, 1L, true),
                tcpEndpoint("ssh.dir", "phone-herdr", TunnelProvider.PINGGY, 2L, true)),
            List.of(new Gadget("phone-herdr", Provider.TERMUX, Optional.of("hash"))),
            List.of(
                new PublishedName("ssh.dir", "127.0.0.1:8022", "phone-herdr", 1L, EXPIRES, NOW)),
            List.of(),
            List.of(),
            List.of(),
            Optional.empty());

    NetworkGraph graph = new NetworkGraphBuilder().build(inputs, NOW);

    assertEquals("127.0.0.1:8022", node(graph, "process:ssh-termux").label());
    assertEquals("sshd", node(graph, "process:ssh.dir").label());
    assertEquals(false, hasAttribute(node(graph, "process:ssh-termux"), "hostKeyFingerprint"));
    assertEquals(false, hasAttribute(node(graph, "service:ssh-termux"), "hostKeyFingerprint"));
    assertEquals(true, hasAttribute(node(graph, "process:ssh.dir"), "hostKeyFingerprint"));
    assertEquals("ssh", connection(graph, "conn:route:ssh-termux").protocol());
  }

  private static void emptyDirectoryHasOnlyPhoneDevice() {
    NetworkGraph graph =
        new NetworkGraphBuilder()
            .build(
                new NetworkGraphInputs(
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    Optional.empty()),
                NOW);

    assertEquals(1, graph.nodes().size());
    assertEquals("device:phone", graph.nodes().get(0).id());
    assertEquals("directory", attribute(graph.nodes().get(0), "role"));
    assertEquals(0, graph.connections().size());
  }

  private static void rejectsNullInputsAndInvalidTime() {
    NetworkGraphBuilder builder = new NetworkGraphBuilder();
    assertThrows(IllegalArgumentException.class, () -> builder.build(null, NOW));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            builder.build(
                new NetworkGraphInputs(
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    Optional.empty()),
                -1L));
  }

  private static Route route(String name, TunnelProvider tunnelProvider) {
    return new Route(
        name,
        Provider.NIXOS,
        Protocol.HTTP_API,
        "/" + name,
        "http://127.0.0.1:7684",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        tunnelProvider,
        ResolutionMode.REDIRECT,
        TunnelOwner.SERVICE,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "via ttyd");
  }

  private static Route sshRoute(String name) {
    return new Route(
        name,
        Provider.TERMUX,
        Protocol.SSH,
        "/ssh",
        "127.0.0.1:8022",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.PINGGY,
        ResolutionMode.REDIRECT,
        TunnelOwner.SERVICE,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "ssh service");
  }

  private static Endpoint tcpEndpoint(
      String service, String gadget, TunnelProvider provider, long generation, boolean live) {
    long expiresAt = live ? EXPIRES : NOW - 1_000L;
    long leaseExpiresAt = live ? LEASE_EXPIRES : NOW - 1_000L;
    return new Endpoint(
        service,
        gadget,
        provider,
        TunnelOwner.SERVICE,
        "tcp://pinggy.example:2222",
        generation,
        NOW - 10_000L,
        expiresAt,
        live ? EndpointHealth.HEALTHY : EndpointHealth.UNHEALTHY,
        leaseExpiresAt,
        Optional.empty(),
        List.of());
  }

  private static Endpoint endpoint(
      String service, String gadget, TunnelProvider provider, long generation, boolean live) {
    long expiresAt = live ? EXPIRES : NOW - 1_000L;
    long leaseExpiresAt = live ? LEASE_EXPIRES : NOW - 1_000L;
    return new Endpoint(
        service,
        gadget,
        provider,
        TunnelOwner.SERVICE,
        "https://x.ngrok.app",
        generation,
        NOW - 10_000L,
        expiresAt,
        live ? EndpointHealth.HEALTHY : EndpointHealth.UNHEALTHY,
        leaseExpiresAt,
        Optional.empty(),
        List.of());
  }

  private static ManagedService managed(String service, int localPort) {
    return new ManagedService(
        service,
        localPort,
        ProviderStrategy.auto(
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static TunnelCapabilities ngrokCapabilities() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP, TunnelProtocol.TCP),
        AddressShape.PUBLIC_URL,
        Optional.of(Duration.ofMinutes(60)),
        true,
        false,
        Set.of(TunnelAuth.ACCOUNT_TOKEN),
        RunnerRequirement.binary("ngrok"),
        "free plan quota");
  }

  private static GraphNode node(NetworkGraph graph, String id) {
    for (GraphNode node : graph.nodes()) {
      if (node.id().equals(id)) {
        return node;
      }
    }
    throw new AssertionError("missing node: " + id);
  }

  private static GraphConnection connection(NetworkGraph graph, String id) {
    for (GraphConnection connection : graph.connections()) {
      if (connection.id().equals(id)) {
        return connection;
      }
    }
    throw new AssertionError("missing connection: " + id);
  }

  private static String attribute(GraphNode node, String name) {
    for (GraphAttribute attribute : node.attributes()) {
      if (attribute.name().equals(name)) {
        return attribute.value();
      }
    }
    throw new AssertionError("missing node attribute: " + name);
  }

  private static boolean hasAttribute(GraphNode node, String name) {
    for (GraphAttribute attribute : node.attributes()) {
      if (attribute.name().equals(name)) {
        return true;
      }
    }
    return false;
  }

  private static String attribute(GraphConnection connection, String name) {
    for (GraphAttribute attribute : connection.attributes()) {
      if (attribute.name().equals(name)) {
        return attribute.value();
      }
    }
    throw new AssertionError("missing connection attribute: " + name);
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
