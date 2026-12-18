package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.IOException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for the HTTP through-tunnel health probe. */
public final class HttpTunnelHealthProbeTest {
  public static void main(String[] args) throws Exception {
    reachableStatusBelow500IsHealthy();
    serverErrorsAreUnhealthy();
    transientServerErrorsAreRetriedUntilHealthy();
    unreachableAndUnsupportedAddressesAreUnhealthy();
    listeningTcpEndpointIsHealthy();
    refusedAndMalformedTcpEndpointsAreUnhealthy();
    timeoutsAreUnhealthy();
    invalidInputsAreRejected();
    System.out.println("PASS HttpTunnelHealthProbeTest");
  }

  private static void reachableStatusBelow500IsHealthy() throws Exception {
    for (int status : new int[] {200, 302, 404}) {
      try (HttpServer server = server(request -> Response.text(status, "health"))) {
        assertEquals(true, probe().isHealthy(url(server.port())));
      }
    }
  }

  private static void serverErrorsAreUnhealthy() throws Exception {
    try (HttpServer server = server(request -> Response.text(503, "unhealthy"))) {
      HttpTunnelHealthProbe probe =
          new HttpTunnelHealthProbe(Duration.ofSeconds(1), Duration.ZERO, 1);

      assertEquals(false, probe.isHealthy(url(server.port())));
    }
  }

  private static void transientServerErrorsAreRetriedUntilHealthy() throws Exception {
    AtomicInteger requests = new AtomicInteger();
    try (HttpServer server =
        server(request -> {
          int requestNumber = requests.incrementAndGet();
          return Response.text(requestNumber == 1 ? 503 : 200, "health");
        })) {
      HttpTunnelHealthProbe probe =
          new HttpTunnelHealthProbe(Duration.ofSeconds(1), Duration.ofMillis(10), 2);

      assertEquals(true, probe.isHealthy(url(server.port())));
      assertEquals(2, requests.get());
    }
  }

  private static void unreachableAndUnsupportedAddressesAreUnhealthy() {
    HttpTunnelHealthProbe probe =
        new HttpTunnelHealthProbe(Duration.ofMillis(300), Duration.ZERO, 1);

    assertEquals(false, probe.isHealthy("http://127.0.0.1:" + unusedPort() + "/"));
    assertEquals(false, probe.isHealthy("ftp://127.0.0.1/"));
    assertEquals(false, probe.isHealthy("not a url"));
  }

  private static void listeningTcpEndpointIsHealthy() throws Exception {
    try (java.net.ServerSocket socket =
        new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      HttpTunnelHealthProbe probe =
          new HttpTunnelHealthProbe(Duration.ofMillis(500), Duration.ZERO, 1);

      assertEquals(true, probe.isHealthy("tcp://127.0.0.1:" + socket.getLocalPort()));
    }
  }

  private static void refusedAndMalformedTcpEndpointsAreUnhealthy() {
    HttpTunnelHealthProbe probe =
        new HttpTunnelHealthProbe(Duration.ofMillis(300), Duration.ZERO, 1);

    assertEquals(false, probe.isHealthy("tcp://127.0.0.1:" + unusedPort()));
    assertEquals(false, probe.isHealthy("tcp://127.0.0.1"));
    assertEquals(false, probe.isHealthy("tcp://127.0.0.1:70000"));
    assertEquals(false, probe.isHealthy("tcp://:22"));
  }

  private static void timeoutsAreUnhealthy() throws Exception {
    try (HttpServer server =
        server(request -> {
          try {
            Thread.sleep(400);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return Response.text(200, "slow");
        })) {
      HttpTunnelHealthProbe probe =
          new HttpTunnelHealthProbe(Duration.ofMillis(100), Duration.ZERO, 1);

      assertEquals(false, probe.isHealthy(url(server.port())));
    }
  }

  private static void invalidInputsAreRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> new HttpTunnelHealthProbe(null, Duration.ZERO, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HttpTunnelHealthProbe(Duration.ofMillis(-1), Duration.ZERO, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HttpTunnelHealthProbe(Duration.ofMillis(1), null, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HttpTunnelHealthProbe(Duration.ofMillis(1), Duration.ofMillis(-1), 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HttpTunnelHealthProbe(Duration.ofMillis(1), Duration.ZERO, 0));

    HttpTunnelHealthProbe probe =
        new HttpTunnelHealthProbe(Duration.ofMillis(100), Duration.ZERO, 1);
    assertThrows(IllegalArgumentException.class, () -> probe.isHealthy(null));
    assertThrows(IllegalArgumentException.class, () -> probe.isHealthy(" "));
  }

  private static HttpTunnelHealthProbe probe() {
    return new HttpTunnelHealthProbe(Duration.ofSeconds(1), Duration.ZERO, 1);
  }

  private static HttpServer server(HttpServer.Handler handler) throws IOException {
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
    server.start();
    return server;
  }

  private static String url(int port) {
    return "http://127.0.0.1:" + port + "/";
  }

  private static int unusedPort() {
    try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException error) {
      throw new AssertionError(error);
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

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
