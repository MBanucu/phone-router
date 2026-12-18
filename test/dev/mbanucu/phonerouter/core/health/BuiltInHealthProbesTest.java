package dev.mbanucu.phonerouter.core.health;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;

/** JVM tests for the production built-in health probe registrations. */
public final class BuiltInHealthProbesTest {
  public static void main(String[] args) throws Exception {
    registryRegistersAllBuiltIns();
    tunnelRegistryKeepsHttpBelow500AndTcpConnectSemantics();
    tunnelRegistryRejectsMissingTimeout();
    System.out.println("PASS BuiltInHealthProbesTest");
  }

  private static void registryRegistersAllBuiltIns() throws Exception {
    HealthProbeRegistry registry = BuiltInHealthProbes.registry();

    assertEquals(
        List.of(
            HealthProbeKind.HTTP,
            HealthProbeKind.PROCESS_ALIVE,
            HealthProbeKind.SCRIPT,
            HealthProbeKind.SSH_BANNER,
            HealthProbeKind.TCP,
            HealthProbeKind.WEBSOCKET),
        registry.probes().stream().map(HealthProbe::kind).toList());
    assertEquals(
        Duration.ofSeconds(2), registry.require(HealthProbeKind.HTTP).capabilities().timeout());
    assertEquals(
        Duration.ofSeconds(2), registry.require(HealthProbeKind.TCP).capabilities().timeout());
  }

  private static void tunnelRegistryKeepsHttpBelow500AndTcpConnectSemantics() throws Exception {
    try (HttpServer server = server(request -> Response.text(404, "missing"))) {
      HealthProbeRegistry registry = BuiltInHealthProbes.tunnelRegistry(Duration.ofSeconds(1));
      assertEquals(
          Duration.ofSeconds(1), registry.require(HealthProbeKind.HTTP).capabilities().timeout());
      assertEquals(
          List.of(
              HealthProbeKind.HTTP,
              HealthProbeKind.PROCESS_ALIVE,
              HealthProbeKind.SCRIPT,
              HealthProbeKind.SSH_BANNER,
              HealthProbeKind.TCP,
              HealthProbeKind.WEBSOCKET),
          registry.probes().stream().map(HealthProbe::kind).toList());

      ProbeResult notFound =
          registry
              .require(HealthProbeKind.HTTP)
              .probe(new UrlTarget("herdr", "http://127.0.0.1:" + server.port() + "/"));
      assertTrue(notFound.healthy(), "4xx proves the tunnel reaches the service");
      assertEquals("HTTP 404", notFound.detail());
    }
    try (HttpServer server = server(request -> Response.text(503, "unhealthy"))) {
      HealthProbeRegistry registry = BuiltInHealthProbes.tunnelRegistry(Duration.ofSeconds(1));
      ProbeResult failed =
          registry
              .require(HealthProbeKind.HTTP)
              .probe(new UrlTarget("herdr", "http://127.0.0.1:" + server.port() + "/"));
      assertTrue(!failed.healthy(), "5xx is unhealthy");
      assertEquals("HTTP 503", failed.detail());
    }
    try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      HealthProbeRegistry registry = BuiltInHealthProbes.tunnelRegistry(Duration.ofSeconds(1));
      ProbeResult connected =
          registry
              .require(HealthProbeKind.TCP)
              .probe(new HostPortTarget("ssh", "127.0.0.1", listener.getLocalPort()));
      assertTrue(connected.healthy(), "listening tcp port is healthy");
      assertEquals("connected", connected.detail());
    }
    HealthProbeRegistry registry = BuiltInHealthProbes.tunnelRegistry(Duration.ofSeconds(1));
    ProbeResult refused =
        registry
            .require(HealthProbeKind.TCP)
            .probe(new HostPortTarget("ssh", "127.0.0.1", unusedPort()));
    assertTrue(!refused.healthy(), "closed port is unhealthy");
    assertContains("connect failed", refused.detail());
  }

  private static void tunnelRegistryRejectsMissingTimeout() {
    assertThrows(IllegalArgumentException.class, () -> BuiltInHealthProbes.tunnelRegistry(null));
    assertThrows(
        IllegalArgumentException.class, () -> BuiltInHealthProbes.tunnelRegistry(Duration.ZERO));
    assertThrows(IllegalArgumentException.class, () -> HttpStatusProbe.nonServerError(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> HttpStatusProbe.nonServerError(Duration.ofMillis(-1)));
  }

  private static HttpServer server(HttpServer.Handler handler) throws IOException {
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
    server.start();
    return server;
  }

  private static int unusedPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
