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

/** JVM tests for the localhost.run ssh -R runner and its public endpoint parser. */
public final class LocalhostRunRunnerTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final String ENDPOINT = "https://f63711e949120e.app.lhr.life";
  private static final Duration READY_TIMEOUT = Duration.ofSeconds(5);

  public static void main(String[] args) throws Exception {
    parserExtractsLhrLifeAndLocalhostRunEndpoints();
    parserRejectsServiceHostsLookalikesAndNull();
    runnerCapabilitiesMatchLocalhostRunDescriptor();
    commandUsesNokeyLocalhostRunOnDefaultPort();
    runnerStartsSshAndReturnsEndpointWithoutExpiry();
    runnerStopsTunnelAndResetsHealth();
    runnerReportsUnhealthyWhenSshExits();
    runnerRejectsInvalidInputAndRepeatedStart();
    missingSshBinaryFailsFast();
    processEndingWithoutEndpointFailsFast();
    startupTimeoutStopsProcess();
    System.out.println("PASS LocalhostRunRunnerTest");
  }

  private static void parserExtractsLhrLifeAndLocalhostRunEndpoints() {
    String banner =
        "Welcome to localhost.run!\n"
            + "To set up and manage custom domains go to https://admin.localhost.run/\n"
            + "https://localhost.run/docs/\n"
            + "f63711e949120e.app.lhr.life tunneled with tls termination, "
            + ENDPOINT
            + "\n";
    assertEquals(Optional.of(ENDPOINT), LocalhostRunOutputParser.findEndpoint(banner));
    assertEquals(
        Optional.of("https://abc.localhost.run"),
        LocalhostRunOutputParser.findEndpoint(
            "abc.localhost.run tunneled, https://abc.localhost.run"));
    assertEquals(
        Optional.of("https://abc.lhr.life"),
        LocalhostRunOutputParser.findEndpoint("http://abc.lhr.life"));
  }

  private static void parserRejectsServiceHostsLookalikesAndNull() {
    assertEquals(Optional.empty(), LocalhostRunOutputParser.findEndpoint(""));
    assertEquals(
        Optional.empty(), LocalhostRunOutputParser.findEndpoint("https://localhost.run/docs/"));
    assertEquals(
        Optional.empty(), LocalhostRunOutputParser.findEndpoint("https://admin.localhost.run/"));
    assertEquals(
        Optional.empty(), LocalhostRunOutputParser.findEndpoint("https://www.localhost.run"));
    assertEquals(Optional.empty(), LocalhostRunOutputParser.findEndpoint("https://lhr.life"));
    assertEquals(
        Optional.empty(),
        LocalhostRunOutputParser.findEndpoint("https://abc.lhr.life.evil.example"));
    assertEquals(Optional.empty(), LocalhostRunOutputParser.findEndpoint("https://evil-lhr.life"));
    assertEquals(Optional.empty(), LocalhostRunOutputParser.findEndpoint("http://localhost:8080"));
    assertEquals(
        Optional.empty(),
        LocalhostRunOutputParser.findEndpoint("https://evil.example/?next=https://abc.lhr.life"));

    IllegalArgumentException nullOutput =
        assertThrows(
            IllegalArgumentException.class, () -> LocalhostRunOutputParser.findEndpoint(null));
    assertContains("output", nullOutput.getMessage());
  }

  private static void runnerCapabilitiesMatchLocalhostRunDescriptor() {
    LocalhostRunRunner runner = new LocalhostRunRunner(() -> NOW);

    assertEquals(TunnelProvider.LOCALHOST_RUN, runner.id());
    TunnelCapabilities capabilities = runner.capabilities();
    assertEquals(EnumSet.of(TunnelProtocol.HTTP), capabilities.protocols());
    assertEquals(AddressShape.PUBLIC_URL, capabilities.addressShape());
    assertEquals(Optional.empty(), capabilities.lifetime());
    assertTrue(!capabilities.expiryKnown(), "localhost.run expiry is not fixed");
    assertTrue(!capabilities.interstitial(), "no browser interstitial");
    assertEquals(Set.of(TunnelAuth.SSH_KEY), capabilities.authModes());
    assertEquals(RunnerRequirement.ssh(), capabilities.runner());
    assertEquals(
        "no signup, rotating lhr.life domains, shared bandwidth", capabilities.quotaNotes());
    assertEquals(EndpointHealth.UNKNOWN, runner.health());
  }

  private static void commandUsesNokeyLocalhostRunOnDefaultPort() {
    List<String> command = new LocalhostRunRunner(() -> NOW).command(8080);

    assertEquals("ssh", command.get(0));
    assertTrue(command.contains("ExitOnForwardFailure=yes"), "fails when forwarding fails");
    assertTrue(command.contains("StrictHostKeyChecking=accept-new"), "pins on first use");
    assertTrue(
        command.stream()
            .anyMatch(part -> part.startsWith("UserKnownHostsFile=") && part.length() > 18),
        "pins known hosts in an explicit file");
    assertTrue(command.contains("ServerAliveInterval=30"), "keepalive enabled");
    assertTrue(command.contains("-T"), "no shell");
    assertTrue(command.contains("BatchMode=yes"), "keeps ssh key-only");
    assertTrue(command.contains("-R80:localhost:8080"), "forwards the local port");
    assertEquals("nokey@localhost.run", command.get(command.size() - 1));
  }

  private static void runnerStartsSshAndReturnsEndpointWithoutExpiry() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "fake-ssh-localhost-run.sh",
              "echo 'To set up and manage custom domains go to https://admin.localhost.run/'\n"
                  + "echo 'f63711e949120e.app.lhr.life tunneled with tls termination, "
                  + ENDPOINT
                  + "'\n"
                  + "exec sleep 300\n");
      LocalhostRunRunner runner = runner(script, Duration.ofSeconds(5));

      TunnelEndpoint endpoint = runner.start(8080);

      assertEquals(
          new TunnelEndpoint(TunnelProvider.LOCALHOST_RUN, ENDPOINT, Optional.empty()), endpoint);
      assertEquals(EndpointHealth.HEALTHY, runner.health());
      runner.stop();
    }
  }

  private static void runnerStopsTunnelAndResetsHealth() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("fake-ssh.sh", "echo '" + ENDPOINT + "'\nexec sleep 300\n");
      LocalhostRunRunner runner = runner(script, Duration.ofSeconds(5));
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
      LocalhostRunRunner runner = runner(script, Duration.ofSeconds(5));
      runner.start(8080);

      assertTrue(
          waitUntil(() -> runner.health() == EndpointHealth.UNHEALTHY), "health turns unhealthy");
      runner.stop();
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerRejectsInvalidInputAndRepeatedStart() throws IOException {
    LocalhostRunRunner fresh = new LocalhostRunRunner(() -> NOW);

    IllegalArgumentException zeroPort =
        assertThrows(IllegalArgumentException.class, () -> fresh.start(0));
    assertContains("localPort", zeroPort.getMessage());
    IllegalArgumentException highPort =
        assertThrows(IllegalArgumentException.class, () -> fresh.start(65536));
    assertContains("localPort", highPort.getMessage());

    IllegalArgumentException blankBinary =
        assertThrows(
            IllegalArgumentException.class,
            () -> new LocalhostRunRunner(" ", () -> NOW, Duration.ofSeconds(1)));
    assertContains("sshBinary", blankBinary.getMessage());
    IllegalArgumentException zeroTimeout =
        assertThrows(
            IllegalArgumentException.class,
            () -> new LocalhostRunRunner("ssh", () -> NOW, Duration.ZERO));
    assertContains("startupTimeout", zeroTimeout.getMessage());

    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("fake-ssh.sh", "echo '" + ENDPOINT + "'\nexec sleep 300\n");
      LocalhostRunRunner running = runner(script, Duration.ofSeconds(5));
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
      LocalhostRunRunner runner = new LocalhostRunRunner(binary, () -> NOW, Duration.ofSeconds(5));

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
      LocalhostRunRunner runner = runner(script, Duration.ofSeconds(5));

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
      LocalhostRunRunner runner = runner(script, Duration.ofMillis(500));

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

  private static LocalhostRunRunner runner(Path script, Duration timeout) {
    return new LocalhostRunRunner(script.toString(), () -> NOW, timeout);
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
      root = Files.createTempDirectory("localhost-run-runner-test");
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
