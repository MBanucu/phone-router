package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** JVM tests for the Tailscale serve runner and tailnet endpoint parser. */
public final class TailscaleServeRunnerTest {
  private static final String HOST = "phone-router-phone.tail12345.ts.net";
  private static final Duration READY_TIMEOUT = Duration.ofSeconds(10);

  public static void main(String[] args) throws Exception {
    parserExtractsTailnetEndpoint();
    parserRejectsLookalikesAndEmbeddedUrls();
    parserRejectsUnsupportedProtocolAndNullLine();
    constructorRejectsInvalidArguments();
    httpCommandServesLoopback();
    tcpCommandForwardsPort();
    socketOptionIsPassedBeforeServe();
    runnerStartsServeAndReturnsEndpoint();
    runnerStartsTcpServeAndReturnsEndpoint();
    runnerStopsProcessAndIsIdempotent();
    runnerReportsHealthAsProcessLivesAndDies();
    runnerRejectsInvalidPortAndConcurrentStart();
    missingBinaryFailsFast();
    earlyExitFailsWithOutput();
    startupTimeoutStopsProcess();
    System.out.println("PASS TailscaleServeRunnerTest");
  }

  private static void parserExtractsTailnetEndpoint() {
    TailscaleServeEndpointParser parser = new TailscaleServeEndpointParser(TunnelProtocol.HTTP);
    assertEquals(
        Optional.of("http://" + HOST + ":18080"), parser.endpointIn("http://" + HOST + ":18080/"));
    assertEquals(
        Optional.of("https://" + HOST),
        parser.endpointIn("Available within your tailnet: https://" + HOST + "/"));
    assertEquals(Optional.of("http://" + HOST), parser.endpointIn("http://" + HOST + "/"));
    assertEquals(
        Optional.of("http://" + HOST + ":8080"),
        parser.endpointIn("ready at http://" + HOST.toUpperCase() + ":8080/ now"));
    TailscaleServeEndpointParser tcp = new TailscaleServeEndpointParser(TunnelProtocol.TCP);
    assertEquals(
        Optional.of("tcp://" + HOST + ":18022"), tcp.endpointIn("|-- tcp://" + HOST + ":18022"));
    assertEquals(Optional.empty(), tcp.endpointIn("|-- tcp://100.72.136.7:18022"));
    assertThrows(IllegalArgumentException.class, () -> parser.endpointIn(null));
  }

  private static void parserRejectsLookalikesAndEmbeddedUrls() {
    TailscaleServeEndpointParser parser = new TailscaleServeEndpointParser(TunnelProtocol.HTTP);
    assertEquals(Optional.empty(), parser.endpointIn("http://localhost:8080"));
    assertEquals(Optional.empty(), parser.endpointIn("https://evilts.net"));
    assertEquals(Optional.empty(), parser.endpointIn("https://ts.net"));
    assertEquals(Optional.empty(), parser.endpointIn("https://phone.ts.net"));
    assertEquals(Optional.empty(), parser.endpointIn("https://" + HOST + ".evil.example"));
    assertEquals(
        Optional.empty(),
        parser.endpointIn("https://evil.example/?next=https://" + HOST + ":8080/"));
    assertEquals(Optional.empty(), parser.endpointIn("http://" + HOST + ":0"));
    assertEquals(Optional.empty(), parser.endpointIn("http://" + HOST + ":70000"));
    TailscaleServeEndpointParser tcp = new TailscaleServeEndpointParser(TunnelProtocol.TCP);
    assertEquals(Optional.empty(), tcp.endpointIn("tcp://" + HOST + ":0"));
    assertEquals(Optional.empty(), tcp.endpointIn("tcp://" + HOST + ".evil.example:22"));
    assertEquals(
        Optional.empty(), tcp.endpointIn("note tcp://evil.example/?next=tcp://" + HOST + ":22"));
  }

  private static void parserRejectsUnsupportedProtocolAndNullLine() {
    assertThrows(
        IllegalArgumentException.class, () -> new TailscaleServeEndpointParser(TunnelProtocol.UDP));
    assertThrows(IllegalArgumentException.class, () -> new TailscaleServeEndpointParser(null));
    TailscaleServeEndpointParser parser = new TailscaleServeEndpointParser(TunnelProtocol.HTTP);
    assertThrows(IllegalArgumentException.class, () -> parser.endpointIn(null));
  }

  private static void constructorRejectsInvalidArguments() {
    IllegalArgumentException protocol =
        assertThrows(
            IllegalArgumentException.class,
            () -> new TailscaleServeRunner(TunnelProtocol.UDP, "tailscale", "", READY_TIMEOUT));
    assertContains("HTTP or TCP", protocol.getMessage());
    IllegalArgumentException blankBinary =
        assertThrows(
            IllegalArgumentException.class,
            () -> new TailscaleServeRunner(TunnelProtocol.HTTP, " ", "", READY_TIMEOUT));
    assertContains("binary", blankBinary.getMessage());
    IllegalArgumentException nullBinary =
        assertThrows(
            IllegalArgumentException.class,
            () -> new TailscaleServeRunner(TunnelProtocol.HTTP, null, "", READY_TIMEOUT));
    assertContains("binary", nullBinary.getMessage());
    IllegalArgumentException zeroTimeout =
        assertThrows(
            IllegalArgumentException.class,
            () -> new TailscaleServeRunner(TunnelProtocol.HTTP, "tailscale", "", Duration.ZERO));
    assertContains("startupTimeout", zeroTimeout.getMessage());
    IllegalArgumentException negativeTimeout =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new TailscaleServeRunner(
                    TunnelProtocol.HTTP, "tailscale", "", Duration.ofMillis(-1)));
    assertContains("startupTimeout", negativeTimeout.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () -> new TailscaleServeRunner(TunnelProtocol.HTTP, "tailscale", "", null));
  }

  private static void httpCommandServesLoopback() {
    TailscaleServeRunner runner = TailscaleServeRunner.http();
    assertEquals(
        List.of("tailscale", "serve", "--http=8080", "http://127.0.0.1:8080"),
        runner.command(8080));
  }

  private static void tcpCommandForwardsPort() {
    TailscaleServeRunner runner = TailscaleServeRunner.tcp();
    assertEquals(
        List.of("tailscale", "serve", "--tcp=22", "tcp://localhost:22"), runner.command(22));
  }

  private static void socketOptionIsPassedBeforeServe() {
    TailscaleServeRunner runner =
        new TailscaleServeRunner(
            TunnelProtocol.HTTP, "tailscale", " /home/tailscaled.sock ", READY_TIMEOUT);
    assertEquals(
        List.of(
            "tailscale",
            "--socket=/home/tailscaled.sock",
            "serve",
            "--http=8080",
            "http://127.0.0.1:8080"),
        runner.command(8080));
  }

  private static void runnerStartsServeAndReturnsEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "tailscale",
              "echo 'Available within your tailnet:'\n"
                  + "echo 'http://"
                  + HOST
                  + ":8080/'\n"
                  + "echo '|-- proxy http://127.0.0.1:8080'\n"
                  + "exec sleep 300\n");
      TailscaleServeRunner runner = runner(TunnelProtocol.HTTP, script, READY_TIMEOUT);
      try {
        TunnelEndpoint endpoint = runner.start(8080);
        assertEquals(
            new TunnelEndpoint(
                TunnelProvider.TAILSCALE_SERVE, "http://" + HOST + ":8080", Optional.empty()),
            endpoint);
        assertEquals(EndpointHealth.HEALTHY, runner.health());
        TunnelCapabilities caps = runner.capabilities();
        assertEquals(TunnelProvider.TAILSCALE_SERVE, runner.id());
        assertEquals(Set.of(TunnelProtocol.HTTP), caps.protocols());
        assertEquals(AddressShape.PUBLIC_URL, caps.addressShape());
        assertEquals(false, caps.expiryKnown());
        assertEquals(false, caps.interstitial());
        assertEquals(Set.of(TunnelAuth.ACCOUNT_TOKEN), caps.authModes());
        assertEquals(RunnerRequirement.binary("tailscale"), caps.runner());
        assertContains("tailnet", caps.quotaNotes());
      } finally {
        runner.stop();
      }
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerStartsTcpServeAndReturnsEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "tailscale",
              "echo 'Available within your tailnet:'\n"
                  + "echo '|-- tcp://"
                  + HOST
                  + ":18022'\n"
                  + "echo '|--> tcp://localhost:18022'\n"
                  + "exec sleep 300\n");
      TailscaleServeRunner runner = runner(TunnelProtocol.TCP, script, READY_TIMEOUT);
      try {
        TunnelEndpoint endpoint = runner.start(18022);
        assertEquals(
            new TunnelEndpoint(
                TunnelProvider.TAILSCALE_SERVE, "tcp://" + HOST + ":18022", Optional.empty()),
            endpoint);
        assertEquals(EndpointHealth.HEALTHY, runner.health());
        assertEquals(
            Set.of(TunnelProtocol.TCP), TailscaleServeRunner.tcp().capabilities().protocols());
      } finally {
        runner.stop();
      }
    }
  }

  private static void runnerStopsProcessAndIsIdempotent() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("tailscale", "echo 'http://" + HOST + ":8080/'\nexec sleep 300\n");
      TailscaleServeRunner runner = runner(TunnelProtocol.HTTP, script, READY_TIMEOUT);
      runner.start(8080);
      runner.stop();
      runner.stop();
      runner.start(8081);
      assertEquals(EndpointHealth.HEALTHY, runner.health());
      runner.stop();
    }
  }

  private static void runnerReportsHealthAsProcessLivesAndDies() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path die = workspace.file("die");
      Path script =
          workspace.script(
              "tailscale",
              "echo 'http://"
                  + HOST
                  + ":3000/'\nwhile [ ! -f '"
                  + die
                  + "' ]; do sleep 0.05; done\n");
      TailscaleServeRunner runner = runner(TunnelProtocol.HTTP, script, READY_TIMEOUT);
      try {
        runner.start(3000);
        assertEquals(EndpointHealth.HEALTHY, runner.health());
        Files.writeString(die, "stop");
        assertTrue(
            waitUntil(() -> runner.health() == EndpointHealth.UNHEALTHY), "unhealthy after death");
      } finally {
        runner.stop();
      }
    }
  }

  private static void runnerRejectsInvalidPortAndConcurrentStart() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("tailscale", "echo 'http://" + HOST + ":8080/'\nexec sleep 300\n");
      TailscaleServeRunner runner = runner(TunnelProtocol.HTTP, script, READY_TIMEOUT);
      IllegalArgumentException low =
          assertThrows(IllegalArgumentException.class, () -> runner.start(0));
      assertContains("localPort", low.getMessage());
      IllegalArgumentException high =
          assertThrows(IllegalArgumentException.class, () -> runner.start(70000));
      assertContains("localPort", high.getMessage());
      try {
        runner.start(8080);
        IllegalStateException repeated =
            assertThrows(IllegalStateException.class, () -> runner.start(8081));
        assertContains("already", repeated.getMessage());
      } finally {
        runner.stop();
      }
    }
  }

  private static void missingBinaryFailsFast() {
    String binary = "phone-router-no-such-tailscale";
    TailscaleServeRunner runner =
        new TailscaleServeRunner(TunnelProtocol.HTTP, binary, "", Duration.ofSeconds(2));
    TunnelBinaryMissingException error =
        assertThrows(TunnelBinaryMissingException.class, () -> runner.start(8080));
    assertContains(binary, error.getMessage());
    assertContains("Install", error.getMessage());
    assertEquals(binary, error.command());
    assertEquals(EndpointHealth.UNKNOWN, runner.health());
  }

  private static void earlyExitFailsWithOutput() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("tailscale", "echo 'Serve is not enabled on your tailnet.'\nexit 1\n");
      TailscaleServeRunner runner = runner(TunnelProtocol.HTTP, script, Duration.ofSeconds(5));
      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));
      assertContains("exited", error.getMessage());
      assertContains("Serve is not enabled", error.getMessage());
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void startupTimeoutStopsProcess() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path pidFile = workspace.file("pid");
      Path script = workspace.script("tailscale", "echo $$ > '" + pidFile + "'\nexec sleep 300\n");
      TailscaleServeRunner runner = runner(TunnelProtocol.HTTP, script, Duration.ofMillis(500));
      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));
      assertContains("did not print", error.getMessage());
      assertTrue(Files.exists(pidFile), "script ran");
      assertTrue(waitUntil(() -> !pidAlive(pidFile)), "timed out process killed");
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static TailscaleServeRunner runner(
      TunnelProtocol protocol, Path script, Duration timeout) {
    return new TailscaleServeRunner(protocol, script.toString(), "", timeout);
  }

  private static boolean pidAlive(Path pidFile) {
    try {
      long pid = Long.parseLong(Files.readString(pidFile).strip());
      return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    } catch (IOException e) {
      return false;
    }
  }

  private static boolean waitUntil(BooleanSupplier condition) {
    long deadline = System.nanoTime() + READY_TIMEOUT.toNanos();
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) return true;
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return condition.getAsBoolean();
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) return type.cast(error);
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName());
  }

  private static void assertContains(String needle, String actual) {
    if (actual == null || !actual.contains(needle))
      throw new AssertionError("expected <" + actual + "> to contain <" + needle + ">");
  }

  private static void assertTrue(boolean c, String m) {
    if (!c) throw new AssertionError(m);
  }

  private static void assertEquals(Object e, Object a) {
    if (e == null ? a != null : !e.equals(a))
      throw new AssertionError("expected <" + e + "> but was <" + a + ">");
  }

  private static final class Workspace implements AutoCloseable {
    private final Path root;

    Workspace() throws IOException {
      root = Files.createTempDirectory("tailscale-serve-test");
    }

    Path script(String name, String body) throws IOException {
      Path path = root.resolve(name);
      Files.writeString(path, "#!/bin/sh\n" + body);
      path.toFile().setExecutable(true);
      return path;
    }

    Path file(String name) {
      return root.resolve(name);
    }

    @Override
    public void close() {
      try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
        paths
            .sorted(java.util.Comparator.reverseOrder())
            .forEach(p -> {
              try {
                Files.deleteIfExists(p);
              } catch (IOException ignored) {
              }
            });
      } catch (IOException ignored) {
      }
    }
  }
}
