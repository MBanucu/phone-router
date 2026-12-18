package dev.mbanucu.phonerouter.core.health;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/** JVM tests for the health-probe SPI, registry, capability table and built-in probes. */
public final class HealthProbeTest {

  public static void main(String[] args) throws Exception {
    fakeProbeImplementsSpiAndRegistryResolvesByKind();
    registryRejectsDuplicateAndInvalidProbes();
    registryGeneratesCapabilityTableFromDescriptors();
    httpProbePassesOn200AndFailsOtherStatus();
    tcpProbePassesWhenPortAcceptsAndFailsWhenClosed();
    sshBannerProbeRequiresSshPrefix();
    websocketProbeRequires101Upgrade();
    processAliveProbeDetectsRunningProcess();
    scriptProbeMatchesExitCode();
    targetsAndCapabilitiesValidateInput();
    System.out.println("PASS HealthProbeTest");
  }

  private static void fakeProbeImplementsSpiAndRegistryResolvesByKind() {
    HealthProbeRegistry registry = new HealthProbeRegistry();
    FakeProbe http = new FakeProbe(HealthProbeKind.HTTP, urlCapabilities(), ProbeResult.pass("ok"));
    registry.register(http);

    assertEquals(Optional.of(http), registry.find(HealthProbeKind.HTTP));
    assertEquals(http, registry.require(HealthProbeKind.HTTP));
    assertEquals(Optional.empty(), registry.find(HealthProbeKind.TCP));
    IllegalArgumentException error =
        assertThrows(IllegalArgumentException.class, () -> registry.require(HealthProbeKind.TCP));
    assertContains("tcp", error.getMessage());
    assertEquals(
        ProbeResult.pass("ok"), http.probe(new UrlTarget("herdr", "http://127.0.0.1:8080/")));
  }

  private static void registryRejectsDuplicateAndInvalidProbes() {
    HealthProbeRegistry registry = new HealthProbeRegistry();
    registry.register(new FakeProbe(HealthProbeKind.TCP, hostPortCapabilities(), pass()));
    registry.register(new FakeProbe(HealthProbeKind.HTTP, urlCapabilities(), pass()));

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                registry.register(
                    new FakeProbe(HealthProbeKind.TCP, hostPortCapabilities(), pass())));
    assertContains("already registered", duplicate.getMessage());

    assertThrows(IllegalArgumentException.class, () -> registry.register(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeProbe(null, hostPortCapabilities(), pass())));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeProbe(HealthProbeKind.TCP, null, pass())));
    assertThrows(IllegalArgumentException.class, () -> registry.find(null));
  }

  private static void registryGeneratesCapabilityTableFromDescriptors() {
    HealthProbeRegistry registry = new HealthProbeRegistry();
    registry.register(new FakeProbe(HealthProbeKind.TCP, hostPortCapabilities(), pass()));
    registry.register(new FakeProbe(HealthProbeKind.HTTP, urlCapabilities(), pass()));

    assertEquals(
        List.of(registry.require(HealthProbeKind.HTTP), registry.require(HealthProbeKind.TCP)),
        registry.probes());
    String expected =
        String.join(
            "\n",
            "| Probe | Target | Timeout | Description |",
            "| --- | --- | --- | --- |",
            "| http | url | PT2S | http check |",
            "| tcp | host-port | PT2S | tcp check |");
    assertEquals(expected, registry.capabilityTable());
  }

  private static void httpProbePassesOn200AndFailsOtherStatus() throws Exception {
    try (FakeServer server = serve(socket -> writeHttp(socket, 200))) {
      ProbeResult healthy =
          new HttpStatusProbe()
              .probe(new UrlTarget("herdr", "http://127.0.0.1:" + server.port() + "/_health"));
      assertTrue(healthy.healthy(), "200 is healthy");
      assertEquals("HTTP 200", healthy.detail());
    }
    try (FakeServer server = serve(socket -> writeHttp(socket, 503))) {
      ProbeResult unhealthy =
          new HttpStatusProbe()
              .probe(new UrlTarget("herdr", "http://127.0.0.1:" + server.port() + "/"));
      assertTrue(!unhealthy.healthy(), "503 is unhealthy");
      assertEquals("HTTP 503", unhealthy.detail());
    }
    ProbeResult refused =
        new HttpStatusProbe()
            .probe(new UrlTarget("herdr", "http://127.0.0.1:" + unusedPort() + "/"));
    assertTrue(!refused.healthy(), "closed port is unhealthy");
    assertContains("request failed", refused.detail());

    assertThrows(
        IllegalArgumentException.class,
        () -> new HttpStatusProbe().probe(new HostPortTarget("herdr", "127.0.0.1", 80)));
    ProbeResult wrongScheme =
        new HttpStatusProbe().probe(new UrlTarget("herdr", "ws://127.0.0.1:80/"));
    assertTrue(!wrongScheme.healthy(), "ws is not an http scheme");
    assertContains("unsupported scheme", wrongScheme.detail());
  }

  private static void tcpProbePassesWhenPortAcceptsAndFailsWhenClosed() throws Exception {
    try (FakeServer server = serve(socket -> {})) {
      ProbeResult healthy =
          new TcpConnectProbe().probe(new HostPortTarget("ssh", "127.0.0.1", server.port()));
      assertTrue(healthy.healthy(), "accepted connection is healthy");
      assertEquals("connected", healthy.detail());
    }
    ProbeResult refused =
        new TcpConnectProbe().probe(new HostPortTarget("ssh", "127.0.0.1", unusedPort()));
    assertTrue(!refused.healthy(), "closed port is unhealthy");
    assertContains("connect failed", refused.detail());

    assertThrows(
        IllegalArgumentException.class,
        () -> new TcpConnectProbe().probe(new UrlTarget("ssh", "http://127.0.0.1/")));
  }

  private static void sshBannerProbeRequiresSshPrefix() throws Exception {
    try (FakeServer server = serve(socket -> writeText(socket, "SSH-2.0-OpenSSH_9.9\r\n"))) {
      ProbeResult healthy =
          new SshBannerProbe().probe(new HostPortTarget("ssh", "127.0.0.1", server.port()));
      assertTrue(healthy.healthy(), "SSH banner is healthy");
      assertContains("SSH-2.0-OpenSSH_9.9", healthy.detail());
    }
    try (FakeServer server = serve(socket -> writeText(socket, "HTTP/1.1 200 OK\r\n"))) {
      ProbeResult notSsh =
          new SshBannerProbe().probe(new HostPortTarget("ssh", "127.0.0.1", server.port()));
      assertTrue(!notSsh.healthy(), "non-SSH banner is unhealthy");
      assertContains("unexpected banner", notSsh.detail());
    }
    try (FakeServer server = serve(socket -> {})) {
      ProbeResult closed =
          new SshBannerProbe().probe(new HostPortTarget("ssh", "127.0.0.1", server.port()));
      assertTrue(!closed.healthy(), "closed connection is unhealthy");
      assertContains("closed before banner", closed.detail());
    }
    ProbeResult refused =
        new SshBannerProbe().probe(new HostPortTarget("ssh", "127.0.0.1", unusedPort()));
    assertTrue(!refused.healthy(), "closed port is unhealthy");
    assertContains("banner read failed", refused.detail());
    assertThrows(
        IllegalArgumentException.class,
        () -> new SshBannerProbe().probe(new ProcessTarget("ssh", 1L)));
  }

  private static void websocketProbeRequires101Upgrade() throws Exception {
    AtomicReference<String> request = new AtomicReference<>();
    try (FakeServer server =
        serve(socket -> {
          request.set(readRequestHead(socket));
          writeResponse(socket, "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\n\r\n");
        })) {
      ProbeResult healthy =
          new WebSocketUpgradeProbe()
              .probe(new UrlTarget("events", "ws://127.0.0.1:" + server.port() + "/_events"));
      assertTrue(healthy.healthy(), "101 upgrade is healthy");
      assertEquals("WebSocket 101", healthy.detail());
      assertContains("Upgrade: websocket", request.get());
      assertContains("Sec-WebSocket-Key:", request.get());
      assertContains("GET /_events HTTP/1.1", request.get());
    }
    try (FakeServer server = serve(socket -> writeHttp(socket, 200))) {
      ProbeResult rejected =
          new WebSocketUpgradeProbe()
              .probe(new UrlTarget("events", "ws://127.0.0.1:" + server.port() + "/_events"));
      assertTrue(!rejected.healthy(), "200 is not an upgrade");
      assertContains("expected 101", rejected.detail());
    }
    try (FakeServer server = serve(socket -> {})) {
      ProbeResult closed =
          new WebSocketUpgradeProbe()
              .probe(new UrlTarget("events", "ws://127.0.0.1:" + server.port() + "/"));
      assertTrue(!closed.healthy(), "closed connection is unhealthy");
      assertContains("expected 101", closed.detail());
    }
    ProbeResult wrongScheme =
        new WebSocketUpgradeProbe().probe(new UrlTarget("events", "http://127.0.0.1:80/"));
    assertTrue(!wrongScheme.healthy(), "http is not a ws scheme");
    assertContains("unsupported scheme", wrongScheme.detail());
    ProbeResult refused =
        new WebSocketUpgradeProbe()
            .probe(new UrlTarget("events", "ws://127.0.0.1:" + unusedPort() + "/"));
    assertTrue(!refused.healthy(), "closed port is unhealthy");
    assertContains("upgrade failed", refused.detail());
    assertThrows(
        IllegalArgumentException.class,
        () -> new WebSocketUpgradeProbe().probe(new ProcessTarget("events", 1L)));
  }

  private static void processAliveProbeDetectsRunningProcess() throws Exception {
    Process process = new ProcessBuilder("sleep", "30").start();
    try {
      ProbeResult alive = new ProcessAliveProbe().probe(new ProcessTarget("worker", process.pid()));
      assertTrue(alive.healthy(), "running process is healthy");
      assertContains(String.valueOf(process.pid()), alive.detail());

      process.destroyForcibly();
      process.waitFor();
      ProbeResult stopped =
          new ProcessAliveProbe().probe(new ProcessTarget("worker", process.pid()));
      assertTrue(!stopped.healthy(), "stopped process is unhealthy");
      assertContains("process not found", stopped.detail());
    } finally {
      process.destroyForcibly();
    }
    ProbeResult missing = new ProcessAliveProbe().probe(new ProcessTarget("worker", 999_999_999L));
    assertTrue(!missing.healthy(), "missing pid is unhealthy");
    assertThrows(
        IllegalArgumentException.class,
        () -> new ProcessAliveProbe().probe(new HostPortTarget("worker", "127.0.0.1", 80)));
  }

  private static void scriptProbeMatchesExitCode() {
    ProbeResult zero =
        new ScriptExitCodeProbe()
            .probe(ScriptTarget.exitZero("worker", List.of("sh", "-c", "exit 0")));
    assertTrue(zero.healthy(), "exit 0 matches");
    assertEquals("exit code 0", zero.detail());

    ProbeResult custom =
        new ScriptExitCodeProbe()
            .probe(new ScriptTarget("worker", List.of("sh", "-c", "exit 3"), 3));
    assertTrue(custom.healthy(), "expected exit 3 matches");
    assertEquals("exit code 3", custom.detail());

    ProbeResult mismatch =
        new ScriptExitCodeProbe()
            .probe(ScriptTarget.exitZero("worker", List.of("sh", "-c", "exit 3")));
    assertTrue(!mismatch.healthy(), "exit 3 does not match 0");
    assertEquals("exit code 3, expected 0", mismatch.detail());

    ProbeResult timeout =
        new ScriptExitCodeProbe(Duration.ofMillis(200))
            .probe(ScriptTarget.exitZero("worker", List.of("sh", "-c", "sleep 5")));
    assertTrue(!timeout.healthy(), "slow script times out");
    assertContains("timed out", timeout.detail());

    ProbeResult missingBinary =
        new ScriptExitCodeProbe()
            .probe(ScriptTarget.exitZero("worker", List.of("phone-router-no-such-command")));
    assertTrue(!missingBinary.healthy(), "missing command is unhealthy");
    assertContains("script failed to start", missingBinary.detail());

    assertThrows(
        IllegalArgumentException.class,
        () -> new ScriptExitCodeProbe().probe(new UrlTarget("worker", "http://127.0.0.1/")));
  }

  private static void targetsAndCapabilitiesValidateInput() {
    UrlTarget url = new UrlTarget("herdr", "https://herdr.example/app");
    assertEquals("herdr", url.service());
    assertEquals(ProbeTargetType.URL, url.targetType());
    HostPortTarget hostPort = new HostPortTarget("ssh", "127.0.0.1", 22);
    assertEquals(ProbeTargetType.HOST_PORT, hostPort.targetType());
    ProcessTarget process = new ProcessTarget("worker", 42L);
    assertEquals(ProbeTargetType.PROCESS, process.targetType());
    ScriptTarget script = ScriptTarget.exitZero("worker", List.of("sh", "-c", "true"));
    assertEquals(ProbeTargetType.SCRIPT, script.targetType());
    assertEquals(0, script.expectedExitCode());

    assertThrows(IllegalArgumentException.class, () -> new UrlTarget(" ", "http://host/"));
    assertThrows(IllegalArgumentException.class, () -> new UrlTarget("a/b", "http://host/"));
    assertThrows(IllegalArgumentException.class, () -> new UrlTarget("herdr", " "));
    assertThrows(IllegalArgumentException.class, () -> new UrlTarget("herdr", "/relative"));
    assertThrows(IllegalArgumentException.class, () -> new UrlTarget("herdr", "http:///path"));
    assertThrows(IllegalArgumentException.class, () -> new HostPortTarget("ssh", " ", 22));
    assertThrows(IllegalArgumentException.class, () -> new HostPortTarget("ssh", "host", 0));
    assertThrows(IllegalArgumentException.class, () -> new HostPortTarget("ssh", "host", 65536));
    assertThrows(IllegalArgumentException.class, () -> new ProcessTarget("worker", 0L));
    assertThrows(IllegalArgumentException.class, () -> new ScriptTarget("worker", List.of(), 0));
    assertThrows(
        IllegalArgumentException.class, () -> new ScriptTarget("worker", List.of("sh", " "), 0));

    HealthProbeCapabilities capabilities =
        new HealthProbeCapabilities(ProbeTargetType.URL, Duration.ofSeconds(2), " http check ");
    assertEquals(ProbeTargetType.URL, capabilities.targetType());
    assertEquals(Duration.ofSeconds(2), capabilities.timeout());
    assertEquals("http check", capabilities.description());
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeCapabilities(null, Duration.ofSeconds(2), "desc"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeCapabilities(ProbeTargetType.URL, Duration.ZERO, "desc"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeCapabilities(ProbeTargetType.URL, Duration.ofSeconds(-1), "desc"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeCapabilities(ProbeTargetType.URL, Duration.ofSeconds(2), " "));

    assertEquals(ProbeResult.fail("bad"), new ProbeResult(false, "bad"));
    assertThrows(IllegalArgumentException.class, () -> new ProbeResult(true, " "));

    assertEquals(HealthProbeKind.HTTP, HealthProbeKind.fromWire("http"));
    assertEquals("ssh-banner", HealthProbeKind.SSH_BANNER.wireValue());
    assertThrows(IllegalArgumentException.class, () -> HealthProbeKind.fromWire(null));
    assertThrows(IllegalArgumentException.class, () -> HealthProbeKind.fromWire("bogus"));
    assertEquals(ProbeTargetType.HOST_PORT, ProbeTargetType.fromWire("host-port"));
    assertThrows(IllegalArgumentException.class, () -> ProbeTargetType.fromWire(null));
    assertThrows(IllegalArgumentException.class, () -> ProbeTargetType.fromWire("bogus"));
  }

  private static ProbeResult pass() {
    return ProbeResult.pass("ok");
  }

  private static HealthProbeCapabilities urlCapabilities() {
    return new HealthProbeCapabilities(ProbeTargetType.URL, Duration.ofSeconds(2), "http check");
  }

  private static HealthProbeCapabilities hostPortCapabilities() {
    return new HealthProbeCapabilities(
        ProbeTargetType.HOST_PORT, Duration.ofSeconds(2), "tcp check");
  }

  private static FakeServer serve(ConnectionHandler handler) throws IOException {
    return new FakeServer(handler);
  }

  private static void writeHttp(Socket socket, int status) throws IOException {
    readRequestHead(socket);
    writeResponse(
        socket, "HTTP/1.1 " + status + " X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
  }

  private static void writeText(Socket socket, String text) throws IOException {
    writeResponse(socket, text);
  }

  private static void writeResponse(Socket socket, String response) throws IOException {
    socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));
    socket.getOutputStream().flush();
  }

  private static String readRequestHead(Socket socket) throws IOException {
    BufferedReader reader =
        new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    StringBuilder head = new StringBuilder();
    String line;
    while ((line = reader.readLine()) != null && !line.isEmpty()) {
      head.append(line).append('\n');
    }
    return head.toString();
  }

  private static int unusedPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  @FunctionalInterface
  private interface ConnectionHandler {
    void handle(Socket socket) throws IOException;
  }

  private static final class FakeServer implements AutoCloseable {
    private final ServerSocket serverSocket;
    private final Thread thread;

    FakeServer(ConnectionHandler handler) throws IOException {
      serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
      thread =
          new Thread(
              () -> {
                try (Socket socket = serverSocket.accept()) {
                  handler.handle(socket);
                } catch (IOException ignored) {
                  // The test closes the server socket when the probe is done.
                }
              },
              "fake-health-server");
      thread.setDaemon(true);
      thread.start();
    }

    int port() {
      return serverSocket.getLocalPort();
    }

    @Override
    public void close() throws IOException {
      serverSocket.close();
    }
  }

  private static final class FakeProbe implements HealthProbe {
    private final HealthProbeKind kind;
    private final HealthProbeCapabilities capabilities;
    private final ProbeResult result;

    FakeProbe(HealthProbeKind kind, HealthProbeCapabilities capabilities, ProbeResult result) {
      this.kind = kind;
      this.capabilities = capabilities;
      this.result = result;
    }

    @Override
    public HealthProbeKind kind() {
      return kind;
    }

    @Override
    public HealthProbeCapabilities capabilities() {
      return capabilities;
    }

    @Override
    public ProbeResult probe(HealthTarget target) {
      return result;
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
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
