package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** JVM tests for the Pinggy ssh -R runner and its public endpoint parser. */
public final class PinggyRunnerTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + Duration.ofMinutes(60).toMillis();
  private static final Duration READY_TIMEOUT = Duration.ofSeconds(5);

  public static void main(String[] args) throws Exception {
    parserExtractsHttpsEndpointFromPinggyOutput();
    parserExtractsTcpEndpointWithPort();
    parserRejectsNonPinggyAndReservedHosts();
    parserIgnoresOverflowingPortAndContinues();
    runnerCapabilitiesMatchPinggyDescriptor();
    httpCommandUsesPinggyHost();
    tcpCommandUsesTcpDestination();
    httpRunnerStartsSshAndReturnsEndpoint();
    tcpRunnerStartsSshWithTcpDestination();
    runnerStopsTunnelAndResetsHealth();
    runnerReportsUnhealthyWhenSshExits();
    runnerRejectsInvalidInputAndRepeatedStart();
    missingSshBinaryFailsFast();
    processEndingWithoutEndpointFailsFast();
    startupTimeoutStopsProcess();
    System.out.println("PASS PinggyRunnerTest");
  }

  private static void parserExtractsHttpsEndpointFromPinggyOutput() {
    assertEquals(
        Optional.of("https://abc.a.pinggy.link"),
        PinggyOutputParser.findEndpoint(
            "Welcome to Pinggy!\n"
                + "You can access local server via following URL(s):\n"
                + "http://abc.a.pinggy.link\n"
                + "https://abc.a.pinggy.link\n"));
    assertEquals(
        Optional.of("https://abc.run.pinggy-free.link"),
        PinggyOutputParser.findEndpoint("visit https://abc.run.pinggy-free.link now"));
    assertEquals(
        Optional.of("https://abc.a.free.pinggy.online"),
        PinggyOutputParser.findEndpoint("https://abc.a.free.pinggy.online"));
    assertEquals(
        Optional.of("https://abc.free.pinggy.net"),
        PinggyOutputParser.findEndpoint("https://abc.free.pinggy.net"));
  }

  private static void parserExtractsTcpEndpointWithPort() {
    assertEquals(
        Optional.of("tcp://rndnj-1-2-3-4.a.free.pinggy.online:37315"),
        PinggyOutputParser.findEndpoint("tcp://rndnj-1-2-3-4.a.free.pinggy.online:37315"));
    assertEquals(
        Optional.of("tcp://abc.a.pinggy.link:11223"),
        PinggyOutputParser.findEndpoint("connect to tcp://abc.a.pinggy.link:11223/now"));
  }

  private static void parserRejectsNonPinggyAndReservedHosts() {
    assertEquals(Optional.empty(), PinggyOutputParser.findEndpoint(""));
    assertEquals(Optional.empty(), PinggyOutputParser.findEndpoint("http://localhost:8080"));
    assertEquals(Optional.empty(), PinggyOutputParser.findEndpoint("https://example.com/tunnel"));
    assertEquals(Optional.empty(), PinggyOutputParser.findEndpoint("https://free.pinggy.io"));
    assertEquals(Optional.empty(), PinggyOutputParser.findEndpoint("https://a.pinggy.io"));
    assertEquals(Optional.empty(), PinggyOutputParser.findEndpoint("https://pinggy.io"));
    assertEquals(Optional.empty(), PinggyOutputParser.findEndpoint("tcp://abc.a.pinggy.link"));
    assertEquals(Optional.empty(), PinggyOutputParser.findEndpoint("tcp://abc.a.pinggy.link:0"));
    assertEquals(
        Optional.empty(), PinggyOutputParser.findEndpoint("tcp://abc.a.pinggy.link:70000"));

    IllegalArgumentException nullOutput =
        assertThrows(IllegalArgumentException.class, () -> PinggyOutputParser.findEndpoint(null));
    assertContains("output", nullOutput.getMessage());
  }

  private static void parserIgnoresOverflowingPortAndContinues() {
    assertEquals(
        Optional.empty(),
        PinggyOutputParser.findEndpoint("tcp://abc.a.pinggy.link:999999999999999999999999"));
    assertEquals(
        Optional.of("https://abc.a.pinggy.link"),
        PinggyOutputParser.findEndpoint(
            "tcp://abc.a.pinggy.link:999999999999999999999999\nhttps://abc.a.pinggy.link"));
  }

  private static void runnerCapabilitiesMatchPinggyDescriptor() {
    PinggyRunner http = PinggyRunner.http(() -> NOW);
    PinggyRunner tcp = PinggyRunner.tcp(() -> NOW);

    assertEquals(TunnelProvider.PINGGY, http.id());
    TunnelCapabilities httpCaps = http.capabilities();
    assertEquals(EnumSet.of(TunnelProtocol.HTTP), httpCaps.protocols());
    assertEquals(EnumSet.of(TunnelProtocol.TCP), tcp.capabilities().protocols());
    assertEquals(AddressShape.PUBLIC_URL, httpCaps.addressShape());
    assertEquals(Optional.of(Duration.ofMinutes(60)), httpCaps.lifetime());
    assertTrue(httpCaps.expiryKnown(), "pinggy expiry is known");
    assertTrue(httpCaps.interstitial(), "pinggy shows a screening page");
    assertEquals(Set.of(TunnelAuth.SSH_KEY), httpCaps.authModes());
    assertEquals(RunnerRequirement.ssh(), httpCaps.runner());
    assertEquals("60 min free, screening page", httpCaps.quotaNotes());
    assertEquals(EndpointHealth.UNKNOWN, http.health());
  }

  private static void httpCommandUsesPinggyHost() {
    PinggyRunner runner = PinggyRunner.http(() -> NOW);
    List<String> command = runner.command(8080);

    assertEquals("ssh", command.get(0));
    assertContainsOption(command, "ExitOnForwardFailure=yes");
    assertContainsOption(command, "StrictHostKeyChecking=accept-new");
    assertContainsOption(command, "ServerAliveInterval=30");
    assertTrue(
        command.stream()
            .anyMatch(part -> part.startsWith("UserKnownHostsFile=") && part.length() > 18),
        "pins known hosts in an explicit file");
    assertTrue(command.contains("BatchMode=yes"), "keeps ssh key-only");
    assertTrue(command.contains("-R0:localhost:8080"), "forwards the local port");
    assertEquals("free.pinggy.io", command.get(command.size() - 1));
  }

  private static void assertContainsOption(List<String> command, String option) {
    assertTrue(command.contains(option), "command contains option " + option + ": " + command);
  }

  private static void tcpCommandUsesTcpDestination() {
    PinggyRunner runner = PinggyRunner.tcp(() -> NOW);
    List<String> command = runner.command(22);

    assertEquals("tcp@free.pinggy.io", command.get(command.size() - 1));
    assertTrue(command.contains("-R0:localhost:22"), "forwards the local port");
    assertTrue(command.contains("ExitOnForwardFailure=yes"), "fails when forwarding fails");
  }

  private static void httpRunnerStartsSshAndReturnsEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "fake-ssh-http.sh",
              "echo 'You can access local server via following URL(s):'\n"
                  + "echo 'http://abc.a.pinggy.link'\n"
                  + "echo 'https://abc.a.pinggy.link'\n"
                  + "exec sleep 300\n");
      PinggyRunner runner = runner(TunnelProtocol.HTTP, script, Duration.ofSeconds(5));

      TunnelEndpoint endpoint = runner.start(8080);

      assertEquals(
          new TunnelEndpoint(
              TunnelProvider.PINGGY, "https://abc.a.pinggy.link", Optional.of(EXPIRES_AT)),
          endpoint);
      assertEquals(EndpointHealth.HEALTHY, runner.health());
      runner.stop();
    }
  }

  private static void tcpRunnerStartsSshWithTcpDestination() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "fake-ssh-tcp.sh", "echo 'tcp://rndnj.a.free.pinggy.online:37315'\nexec sleep 300\n");
      PinggyRunner runner = runner(TunnelProtocol.TCP, script, Duration.ofSeconds(5));

      TunnelEndpoint endpoint = runner.start(22);

      assertEquals(
          new TunnelEndpoint(
              TunnelProvider.PINGGY,
              "tcp://rndnj.a.free.pinggy.online:37315",
              Optional.of(EXPIRES_AT)),
          endpoint);
      runner.stop();
    }
  }

  private static void runnerStopsTunnelAndResetsHealth() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("fake-ssh.sh", "echo 'https://abc.a.pinggy.link'\nexec sleep 300\n");
      PinggyRunner runner = runner(TunnelProtocol.HTTP, script, Duration.ofSeconds(5));
      runner.start(8080);

      runner.stop();

      assertEquals(EndpointHealth.UNKNOWN, runner.health());
      runner.stop();
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerReportsUnhealthyWhenSshExits() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "fake-ssh-dies.sh", "echo 'https://dead.a.pinggy.link'\nsleep 0.3\nexit 1\n");
      PinggyRunner runner = runner(TunnelProtocol.HTTP, script, Duration.ofSeconds(5));
      runner.start(8080);

      assertTrue(
          waitUntil(() -> runner.health() == EndpointHealth.UNHEALTHY), "health turns unhealthy");
      runner.stop();
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerRejectsInvalidInputAndRepeatedStart() throws IOException {
    PinggyRunner fresh = PinggyRunner.http(() -> NOW);

    IllegalArgumentException zeroPort =
        assertThrows(IllegalArgumentException.class, () -> fresh.start(0));
    assertContains("localPort", zeroPort.getMessage());
    IllegalArgumentException highPort =
        assertThrows(IllegalArgumentException.class, () -> fresh.start(65536));
    assertContains("localPort", highPort.getMessage());

    IllegalArgumentException udp =
        assertThrows(
            IllegalArgumentException.class,
            () -> new PinggyRunner(TunnelProtocol.UDP, "ssh", () -> NOW, Duration.ofSeconds(1)));
    assertContains("HTTP or TCP", udp.getMessage());
    IllegalArgumentException blankBinary =
        assertThrows(
            IllegalArgumentException.class,
            () -> new PinggyRunner(TunnelProtocol.HTTP, " ", () -> NOW, Duration.ofSeconds(1)));
    assertContains("sshBinary", blankBinary.getMessage());
    IllegalArgumentException zeroTimeout =
        assertThrows(
            IllegalArgumentException.class,
            () -> new PinggyRunner(TunnelProtocol.HTTP, "ssh", () -> NOW, Duration.ZERO));
    assertContains("startupTimeout", zeroTimeout.getMessage());

    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("fake-ssh.sh", "echo 'https://abc.a.pinggy.link'\nexec sleep 300\n");
      PinggyRunner running = runner(TunnelProtocol.HTTP, script, Duration.ofSeconds(5));
      running.start(8080);

      IllegalStateException repeated =
          assertThrows(IllegalStateException.class, () -> running.start(8081));

      assertContains("already", repeated.getMessage());
      running.stop();
    }
  }

  private static void missingSshBinaryFailsFast() throws IOException {
    try (Workspace workspace = new Workspace()) {
      PinggyRunner runner =
          new PinggyRunner(
              TunnelProtocol.HTTP,
              workspace.file("no-such-ssh").toString(),
              () -> NOW,
              Duration.ofSeconds(5));

      TunnelBinaryMissingException error =
          assertThrows(TunnelBinaryMissingException.class, () -> runner.start(8080));

      assertContains("ssh", error.getMessage());
      assertContains("pkg install openssh", error.getMessage());
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
      runner.stop();
    }
  }

  private static void processEndingWithoutEndpointFailsFast() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("fake-ssh-denied.sh", "echo 'Permission denied (publickey).'\nexit 1\n");
      PinggyRunner runner = runner(TunnelProtocol.HTTP, script, Duration.ofSeconds(5));

      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));

      assertContains("pinggy", error.getMessage());
      assertContains("public endpoint", error.getMessage());
      assertContains("Permission denied", error.getMessage());
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void startupTimeoutStopsProcess() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path pidFile = workspace.file("pid");
      Path script =
          workspace.script("fake-ssh-silent.sh", "echo $$ > '" + pidFile + "'\nexec sleep 300\n");
      PinggyRunner runner = runner(TunnelProtocol.HTTP, script, Duration.ofMillis(500));

      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));

      assertContains("pinggy", error.getMessage());
      assertContains("within 500ms", error.getMessage());
      assertTrue(Files.exists(pidFile), "silent ssh script ran");
      assertTrue(waitUntil(() -> !pidAlive(pidFile)), "timed-out ssh process is killed");
    }
  }

  private static boolean pidAlive(Path pidFile) {
    try {
      long pid = Long.parseLong(Files.readString(pidFile).strip());
      return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    } catch (IOException error) {
      return false;
    }
  }

  private static PinggyRunner runner(TunnelProtocol protocol, Path script, Duration timeout) {
    return new PinggyRunner(protocol, script.toString(), () -> NOW, timeout);
  }

  private static boolean waitUntil(BooleanSupplier condition) {
    long deadline = System.nanoTime() + READY_TIMEOUT.toNanos();
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) {
        return true;
      }
      try {
        Thread.sleep(20);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return condition.getAsBoolean();
  }

  private static final class Workspace implements AutoCloseable {
    private final Path root;

    Workspace() throws IOException {
      root = Files.createTempDirectory("pinggy-runner-test");
    }

    Path file(String name) {
      return root.resolve(name);
    }

    Path script(String name, String body) throws IOException {
      Path path = file(name);
      Files.writeString(path, "#!/bin/sh\n" + body, StandardCharsets.UTF_8);
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
      return path;
    }

    @Override
    public void close() throws IOException {
      try (Stream<Path> paths = Files.walk(root)) {
        paths
            .sorted(Comparator.reverseOrder())
            .forEach(path -> {
              try {
                Files.deleteIfExists(path);
              } catch (IOException error) {
                throw new UncheckedIOException(error);
              }
            });
      }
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
