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

/** JVM tests for the Serveo ssh -R runner and its public endpoint parser. */
public final class ServeoRunnerTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + Duration.ofMinutes(10).toMillis();
  private static final String ENDPOINT =
      "https://e03d2079fe7f8ceb-176-7-216-212.serveousercontent.com";
  private static final Duration READY_TIMEOUT = Duration.ofSeconds(5);

  public static void main(String[] args) throws Exception {
    parserExtractsServeoEndpoints();
    parserRejectsServiceHostsLookalikesAndNull();
    runnerCapabilitiesMatchServeoDescriptor();
    commandUsesServeoHostOverPort443();
    runnerStartsSshAndReturnsTenMinuteEndpoint();
    runnerStopsTunnelAndResetsHealth();
    runnerReportsUnhealthyWhenSshExits();
    runnerRejectsInvalidInputAndRepeatedStart();
    missingSshBinaryFailsFast();
    processEndingWithoutEndpointFailsFast();
    startupTimeoutStopsProcess();
    System.out.println("PASS ServeoRunnerTest");
  }

  private static void parserExtractsServeoEndpoints() {
    String banner =
        "Forwarding HTTP traffic from "
            + ENDPOINT
            + "\n"
            + "Tip (1): Add your SSH key to reserve names and keep URLs stable.\n";
    assertEquals(Optional.of(ENDPOINT), ServeoOutputParser.findEndpoint(banner));
    assertEquals(
        Optional.of("https://abc.serveo.net"),
        ServeoOutputParser.findEndpoint("Forwarding HTTP traffic from https://abc.serveo.net"));
    assertEquals(
        Optional.of("https://abc.serveo.net"),
        ServeoOutputParser.findEndpoint("http://abc.serveo.net"));
  }

  private static void parserRejectsServiceHostsLookalikesAndNull() {
    assertEquals(Optional.empty(), ServeoOutputParser.findEndpoint(""));
    assertEquals(Optional.empty(), ServeoOutputParser.findEndpoint("https://serveo.net"));
    assertEquals(Optional.empty(), ServeoOutputParser.findEndpoint("https://www.serveo.net"));
    assertEquals(
        Optional.empty(), ServeoOutputParser.findEndpoint("https://console.serveo.net/settings"));
    assertEquals(Optional.empty(), ServeoOutputParser.findEndpoint("https://status.serveo.net/"));
    assertEquals(
        Optional.empty(), ServeoOutputParser.findEndpoint("https://abc.serveo.net.evil.example"));
    assertEquals(Optional.empty(), ServeoOutputParser.findEndpoint("https://evil-serveo.net"));
    assertEquals(Optional.empty(), ServeoOutputParser.findEndpoint("http://localhost:8080"));
    assertEquals(
        Optional.empty(),
        ServeoOutputParser.findEndpoint("https://evil.example/?next=https://abc.serveo.net"));

    IllegalArgumentException nullOutput =
        assertThrows(IllegalArgumentException.class, () -> ServeoOutputParser.findEndpoint(null));
    assertContains("output", nullOutput.getMessage());
  }

  private static void runnerCapabilitiesMatchServeoDescriptor() {
    ServeoRunner runner = new ServeoRunner(() -> NOW);

    assertEquals(TunnelProvider.SERVEO, runner.id());
    TunnelCapabilities capabilities = runner.capabilities();
    assertEquals(EnumSet.of(TunnelProtocol.HTTP), capabilities.protocols());
    assertEquals(AddressShape.PUBLIC_URL, capabilities.addressShape());
    assertEquals(Optional.of(Duration.ofMinutes(10)), capabilities.lifetime());
    assertTrue(capabilities.expiryKnown(), "serveo anonymous expiry is known");
    assertTrue(capabilities.interstitial(), "serveo shows a browser warning page");
    assertEquals(Set.of(TunnelAuth.SSH_KEY), capabilities.authModes());
    assertEquals(RunnerRequirement.ssh(), capabilities.runner());
    assertEquals("anonymous 10 min, browser warning page", capabilities.quotaNotes());
    assertEquals(EndpointHealth.UNKNOWN, runner.health());
  }

  private static void commandUsesServeoHostOverPort443() {
    List<String> command = new ServeoRunner(() -> NOW).command(8080);

    assertEquals("ssh", command.get(0));
    assertTrue(command.contains("ExitOnForwardFailure=yes"), "fails when forwarding fails");
    assertTrue(command.contains("StrictHostKeyChecking=accept-new"), "pins on first use");
    assertTrue(
        command.stream()
            .anyMatch(part -> part.startsWith("UserKnownHostsFile=") && part.length() > 18),
        "pins known hosts in an explicit file");
    assertTrue(command.contains("ServerAliveInterval=30"), "keepalive enabled");
    assertTrue(command.contains("443"), "uses port 443");
    assertTrue(command.contains("-T"), "no shell");
    assertTrue(!command.contains("BatchMode=yes"), "keeps keyboard-interactive available");
    assertTrue(command.contains("-R80:localhost:8080"), "forwards the local port");
    assertEquals("serveo.net", command.get(command.size() - 1));
  }

  private static void runnerStartsSshAndReturnsTenMinuteEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "fake-ssh-serveo.sh",
              "echo 'Forwarding HTTP traffic from " + ENDPOINT + "'\n" + "exec sleep 300\n");
      ServeoRunner runner = runner(script, Duration.ofSeconds(5));

      TunnelEndpoint endpoint = runner.start(8080);

      assertEquals(
          new TunnelEndpoint(TunnelProvider.SERVEO, ENDPOINT, Optional.of(EXPIRES_AT)), endpoint);
      assertEquals(EndpointHealth.HEALTHY, runner.health());
      runner.stop();
    }
  }

  private static void runnerStopsTunnelAndResetsHealth() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("fake-ssh.sh", "echo '" + ENDPOINT + "'\nexec sleep 300\n");
      ServeoRunner runner = runner(script, Duration.ofSeconds(5));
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
          workspace.script("fake-ssh-dies.sh", "echo '" + ENDPOINT + "'\nsleep 0.3\nexit 1\n");
      ServeoRunner runner = runner(script, Duration.ofSeconds(5));
      runner.start(8080);

      assertTrue(
          waitUntil(() -> runner.health() == EndpointHealth.UNHEALTHY), "health turns unhealthy");
      runner.stop();
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerRejectsInvalidInputAndRepeatedStart() throws IOException {
    ServeoRunner fresh = new ServeoRunner(() -> NOW);

    IllegalArgumentException zeroPort =
        assertThrows(IllegalArgumentException.class, () -> fresh.start(0));
    assertContains("localPort", zeroPort.getMessage());
    IllegalArgumentException highPort =
        assertThrows(IllegalArgumentException.class, () -> fresh.start(65536));
    assertContains("localPort", highPort.getMessage());

    IllegalArgumentException blankBinary =
        assertThrows(
            IllegalArgumentException.class,
            () -> new ServeoRunner(" ", () -> NOW, Duration.ofSeconds(1)));
    assertContains("sshBinary", blankBinary.getMessage());
    IllegalArgumentException zeroTimeout =
        assertThrows(
            IllegalArgumentException.class,
            () -> new ServeoRunner("ssh", () -> NOW, Duration.ZERO));
    assertContains("startupTimeout", zeroTimeout.getMessage());

    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("fake-ssh.sh", "echo '" + ENDPOINT + "'\nexec sleep 300\n");
      ServeoRunner running = runner(script, Duration.ofSeconds(5));
      running.start(8080);

      IllegalStateException repeated =
          assertThrows(IllegalStateException.class, () -> running.start(8081));

      assertContains("already", repeated.getMessage());
      running.stop();
    }
  }

  private static void missingSshBinaryFailsFast() throws IOException {
    try (Workspace workspace = new Workspace()) {
      String binary = workspace.file("no-such-ssh").toString();
      ServeoRunner runner = new ServeoRunner(binary, () -> NOW, Duration.ofSeconds(5));

      TunnelBinaryMissingException error =
          assertThrows(TunnelBinaryMissingException.class, () -> runner.start(8080));

      assertContains("ssh", error.getMessage());
      assertContains("not available", error.getMessage());
      assertContains("pkg install openssh", error.getMessage());
      assertEquals(binary, error.command());
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
      runner.stop();
    }
  }

  private static void processEndingWithoutEndpointFailsFast() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("fake-ssh-denied.sh", "echo 'Permission denied (publickey).'\nexit 1\n");
      ServeoRunner runner = runner(script, Duration.ofSeconds(5));

      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));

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
      ServeoRunner runner = runner(script, Duration.ofMillis(500));

      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));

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

  private static ServeoRunner runner(Path script, Duration timeout) {
    return new ServeoRunner(script.toString(), () -> NOW, timeout);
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
      root = Files.createTempDirectory("serveo-runner-test");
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
