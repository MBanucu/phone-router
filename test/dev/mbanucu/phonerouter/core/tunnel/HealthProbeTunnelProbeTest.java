package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.health.BuiltInHealthProbes;
import dev.mbanucu.phonerouter.core.health.HealthProbe;
import dev.mbanucu.phonerouter.core.health.HealthProbeCapabilities;
import dev.mbanucu.phonerouter.core.health.HealthProbeKind;
import dev.mbanucu.phonerouter.core.health.HealthProbeRegistry;
import dev.mbanucu.phonerouter.core.health.HealthProbeStrategy;
import dev.mbanucu.phonerouter.core.health.HealthTarget;
import dev.mbanucu.phonerouter.core.health.HostPortTarget;
import dev.mbanucu.phonerouter.core.health.ProbeResult;
import dev.mbanucu.phonerouter.core.health.ProbeTargetType;
import dev.mbanucu.phonerouter.core.health.UrlTarget;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for the HealthProbe SPI backed tunnel health probe and scheme selection. */
public final class HealthProbeTunnelProbeTest {
  public static void main(String[] args) throws Exception {
    selectsProbeKindByEndpointScheme();
    productionProbeMatchesHttpAndTcpTunnelBehavior();
    retriesUntilHealthyAndStopsAtCap();
    interruptedRetryRestoresInterruptFlag();
    missingProbeFailsClosed();
    invalidInputsAreRejected();
    System.out.println("PASS HealthProbeTunnelProbeTest");
  }

  private static void selectsProbeKindByEndpointScheme() {
    HealthProbeRegistry registry = new HealthProbeRegistry();
    ScriptedHttpProbe http =
        new ScriptedHttpProbe(registry, HealthProbeKind.HTTP, ProbeResult.pass("HTTP 200"));
    ScriptedTcpProbe tcp =
        new ScriptedTcpProbe(registry, HealthProbeKind.TCP, ProbeResult.pass("connected"));
    HealthProbeTunnelProbe probe =
        new HealthProbeTunnelProbe(registry, TunnelHealthStrategies.defaults(), Duration.ZERO, 1);

    assertEquals(true, probe.isHealthy("herdr", "https://herdr.example/app?x=1"));
    assertEquals(List.of("herdr:https://herdr.example/app?x=1"), http.targets);
    assertEquals(0, tcp.calls.get());

    assertEquals(true, probe.isHealthy("ssh", "tcp://127.0.0.1:2222"));
    assertEquals(List.of("ssh:127.0.0.1:2222"), tcp.targets);
    assertEquals(1, http.targets.size());
  }

  private static void productionProbeMatchesHttpAndTcpTunnelBehavior() throws Exception {
    HealthProbeTunnelProbe probe =
        new HealthProbeTunnelProbe(
            BuiltInHealthProbes.tunnelRegistry(Duration.ofMillis(500)),
            TunnelHealthStrategies.defaults(),
            Duration.ZERO,
            1);
    for (int status : new int[] {200, 302, 404}) {
      try (HttpServer server =
          new HttpServer(
              InetAddress.getLoopbackAddress(), 0, request -> Response.text(status, "health"))) {
        server.start();
        try {
          assertEquals(true, probe.isHealthy("http://127.0.0.1:" + server.port() + "/"));
        } finally {
          server.close();
        }
      }
    }
    try (HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(), 0, request -> Response.text(503, "unhealthy"))) {
      server.start();
      try {
        assertEquals(false, probe.isHealthy("http://127.0.0.1:" + server.port() + "/"));
      } finally {
        server.close();
      }
    }
    try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      assertEquals(true, probe.isHealthy("ssh", "tcp://127.0.0.1:" + listener.getLocalPort()));
    }
    assertEquals(false, probe.isHealthy("tcp://127.0.0.1:" + unusedPort()));
    assertEquals(false, probe.isHealthy("ftp://127.0.0.1/"));
    assertEquals(false, probe.isHealthy("not a url"));
    assertEquals(false, probe.isHealthy("tcp://127.0.0.1"));
    assertEquals(false, probe.isHealthy("tcp://127.0.0.1:70000"));
    assertEquals(false, probe.isHealthy("tcp://:22"));
    assertEquals(false, probe.isHealthy("http:///path"));
  }

  private static void retriesUntilHealthyAndStopsAtCap() {
    HealthProbeRegistry registry = new HealthProbeRegistry();
    AtomicInteger calls = new AtomicInteger();
    registry.register(
        new HealthProbe() {
          @Override
          public HealthProbeKind kind() {
            return HealthProbeKind.HTTP;
          }

          @Override
          public HealthProbeCapabilities capabilities() {
            return new HealthProbeCapabilities(ProbeTargetType.URL, Duration.ofSeconds(1), "flaky");
          }

          @Override
          public ProbeResult probe(HealthTarget target) {
            return calls.incrementAndGet() == 1
                ? ProbeResult.fail("HTTP 503")
                : ProbeResult.pass("HTTP 200");
          }
        });
    HealthProbeTunnelProbe probe =
        new HealthProbeTunnelProbe(registry, TunnelHealthStrategies.defaults(), Duration.ZERO, 2);
    assertEquals(true, probe.isHealthy("http://127.0.0.1:8080/"));
    assertEquals(2, calls.get());

    HealthProbeRegistry alwaysFails = new HealthProbeRegistry();
    AtomicInteger attempts = new AtomicInteger();
    alwaysFails.register(
        new HealthProbe() {
          @Override
          public HealthProbeKind kind() {
            return HealthProbeKind.HTTP;
          }

          @Override
          public HealthProbeCapabilities capabilities() {
            return new HealthProbeCapabilities(
                ProbeTargetType.URL, Duration.ofSeconds(1), "failing");
          }

          @Override
          public ProbeResult probe(HealthTarget target) {
            attempts.incrementAndGet();
            return ProbeResult.fail("HTTP 503");
          }
        });
    HealthProbeTunnelProbe capped =
        new HealthProbeTunnelProbe(
            alwaysFails, TunnelHealthStrategies.defaults(), Duration.ZERO, 3);
    assertEquals(false, capped.isHealthy("http://127.0.0.1:8080/"));
    assertEquals(3, attempts.get());
  }

  private static void interruptedRetryRestoresInterruptFlag() {
    HealthProbeRegistry registry = new HealthProbeRegistry();
    registry.register(new FailingHttpProbe());
    HealthProbeTunnelProbe probe =
        new HealthProbeTunnelProbe(
            registry, TunnelHealthStrategies.defaults(), Duration.ofMillis(10), 2);
    Thread.currentThread().interrupt();
    try {
      assertEquals(false, probe.isHealthy("http://127.0.0.1:8080/"));
      assertTrue(Thread.currentThread().isInterrupted(), "interrupt flag restored");
    } finally {
      Thread.interrupted();
    }
  }

  private static void missingProbeFailsClosed() {
    HealthProbeTunnelProbe probe =
        new HealthProbeTunnelProbe(
            new HealthProbeRegistry(), TunnelHealthStrategies.defaults(), Duration.ZERO, 1);
    assertEquals(false, probe.isHealthy("http://127.0.0.1:8080/"));
    assertEquals(false, probe.isHealthy("tcp://127.0.0.1:22"));
  }

  private static void invalidInputsAreRejected() {
    HealthProbeRegistry registry = BuiltInHealthProbes.tunnelRegistry(Duration.ofSeconds(1));
    TunnelHealthStrategies strategies = TunnelHealthStrategies.defaults();
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeTunnelProbe(null, strategies, Duration.ZERO, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeTunnelProbe(registry, null, Duration.ZERO, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeTunnelProbe(registry, strategies, null, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeTunnelProbe(registry, strategies, Duration.ofMillis(-1), 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeTunnelProbe(registry, strategies, Duration.ZERO, 0));

    HealthProbeTunnelProbe probe =
        new HealthProbeTunnelProbe(registry, strategies, Duration.ZERO, 1);
    assertThrows(IllegalArgumentException.class, () -> probe.isHealthy(null));
    assertThrows(IllegalArgumentException.class, () -> probe.isHealthy(" "));

    assertThrows(IllegalArgumentException.class, () -> new TunnelHealthStrategies(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new TunnelHealthStrategies(Map.of(" ", strategies.forScheme("http").orElseThrow())));
    java.util.Map<String, HealthProbeStrategy> nullStrategy = new java.util.HashMap<>();
    nullStrategy.put("http", null);
    assertThrows(IllegalArgumentException.class, () -> new TunnelHealthStrategies(nullStrategy));
    java.util.Map<String, HealthProbeStrategy> duplicateScheme = new java.util.LinkedHashMap<>();
    HealthProbeStrategy http = strategies.forScheme("http").orElseThrow();
    duplicateScheme.put("HTTP", http);
    duplicateScheme.put("http", http);
    assertThrows(IllegalArgumentException.class, () -> new TunnelHealthStrategies(duplicateScheme));
    assertThrows(IllegalArgumentException.class, () -> new TunnelHealthStrategies(Map.of()));
    assertEquals(Optional.empty(), strategies.forScheme(null));
    assertEquals(Optional.empty(), strategies.forScheme(" "));
    assertEquals(Optional.empty(), strategies.forScheme("udp"));
    assertEquals(
        Optional.of(HealthProbeKind.HTTP),
        strategies.forScheme("HTTP").map(strategy -> strategy.probes().get(0)));
    assertEquals(
        Optional.of(HealthProbeKind.TCP),
        strategies.forScheme("tcp").map(strategy -> strategy.probes().get(0)));
    assertEquals(
        Optional.of(HealthProbeKind.HTTP),
        strategies.forScheme("https").map(strategy -> strategy.probes().get(0)));
  }

  private static int unusedPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static final class ScriptedHttpProbe implements HealthProbe {
    final List<String> targets = new ArrayList<>();
    private final HealthProbeRegistry registry;
    private final HealthProbeKind kind;
    private final ProbeResult result;

    ScriptedHttpProbe(HealthProbeRegistry registry, HealthProbeKind kind, ProbeResult result) {
      this.registry = registry;
      this.kind = kind;
      this.result = result;
      registry.register(this);
    }

    @Override
    public HealthProbeKind kind() {
      return kind;
    }

    @Override
    public HealthProbeCapabilities capabilities() {
      return new HealthProbeCapabilities(ProbeTargetType.URL, Duration.ofSeconds(1), "http");
    }

    @Override
    public ProbeResult probe(HealthTarget target) {
      UrlTarget url = (UrlTarget) target;
      targets.add(url.service() + ":" + url.url());
      return result;
    }
  }

  private static final class ScriptedTcpProbe implements HealthProbe {
    final List<String> targets = new ArrayList<>();
    final AtomicInteger calls = new AtomicInteger();
    private final HealthProbeRegistry registry;
    private final HealthProbeKind kind;
    private final ProbeResult result;

    ScriptedTcpProbe(HealthProbeRegistry registry, HealthProbeKind kind, ProbeResult result) {
      this.registry = registry;
      this.kind = kind;
      this.result = result;
      registry.register(this);
    }

    @Override
    public HealthProbeKind kind() {
      return kind;
    }

    @Override
    public HealthProbeCapabilities capabilities() {
      return new HealthProbeCapabilities(ProbeTargetType.HOST_PORT, Duration.ofSeconds(1), "tcp");
    }

    @Override
    public ProbeResult probe(HealthTarget target) {
      calls.incrementAndGet();
      HostPortTarget hostPort = (HostPortTarget) target;
      targets.add(hostPort.service() + ":" + hostPort.host() + ":" + hostPort.port());
      return result;
    }
  }

  private static final class FailingHttpProbe implements HealthProbe {
    @Override
    public HealthProbeKind kind() {
      return HealthProbeKind.HTTP;
    }

    @Override
    public HealthProbeCapabilities capabilities() {
      return new HealthProbeCapabilities(ProbeTargetType.URL, Duration.ofSeconds(1), "failing");
    }

    @Override
    public ProbeResult probe(HealthTarget target) {
      return ProbeResult.fail("HTTP 503");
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
