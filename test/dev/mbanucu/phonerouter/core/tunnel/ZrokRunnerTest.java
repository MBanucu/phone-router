package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** JVM tests for the zrok share runner and its endpoint parser. */
public final class ZrokRunnerTest {
  private static final String ENDPOINT = "https://abc123.share.zrok.io";
  private static final Duration READY_TIMEOUT = Duration.ofSeconds(10);

  public static void main(String[] args) throws Exception {
    parserExtractsZrokShareEndpoint();
    parserRejectsNonZrokHostsAndEmbeddedUrls();
    constructorRejectsInvalidArguments();
    defaultCommandUsesZrok2Binary();
    runnerStartsZrokAndReturnsParsedEndpoint();
    runnerReportsHealthAsProcessLivesAndDies();
    runnerStopsProcessAndIsIdempotent();
    runnerRejectsInvalidPortAndConcurrentStart();
    runnerReportsMissingBinaryWithInstallHint();
    runnerRejectsProcessExitBeforeEndpoint();
    runnerTimesOutWhenNoEndpointArrives();
    System.out.println("PASS ZrokRunnerTest");
  }

  private static void parserExtractsZrokShareEndpoint() {
    ZrokEndpointParser parser = new ZrokEndpointParser();
    assertEquals(Optional.of(ENDPOINT), parser.endpointIn("https://abc123.share.zrok.io"));
    assertEquals(Optional.of(ENDPOINT), parser.endpointIn("  | " + ENDPOINT + " |  "));
    assertEquals(
        Optional.of(ENDPOINT),
        parser.endpointIn("access your zrok share at the following endpoints:\n " + ENDPOINT));
    assertEquals(
        Optional.of(ENDPOINT), parser.endpointIn("ready at https://ABC123.SHARE.ZROK.IO/ now"));
    assertThrows(IllegalArgumentException.class, () -> parser.endpointIn(null));
  }

  private static void parserRejectsNonZrokHostsAndEmbeddedUrls() {
    ZrokEndpointParser parser = new ZrokEndpointParser();
    assertEquals(Optional.empty(), parser.endpointIn("http://abc123.share.zrok.io"));
    assertEquals(Optional.empty(), parser.endpointIn("https://share.zrok.io"));
    assertEquals(Optional.empty(), parser.endpointIn("https://evil.share.zrok.io.example"));
    assertEquals(Optional.empty(), parser.endpointIn("https://a.b.share.zrok.io"));
    assertEquals(Optional.empty(), parser.endpointIn(ENDPOINT + ":8443"));
    assertEquals(Optional.empty(), parser.endpointIn("https://evil.example/?next=" + ENDPOINT));
    assertEquals(Optional.empty(), parser.endpointIn("zrok"));
    assertEquals(Optional.empty(), parser.endpointIn("https://zrok.io"));
  }

  private static void constructorRejectsInvalidArguments() {
    IllegalArgumentException blankBinary =
        assertThrows(IllegalArgumentException.class, () -> new ZrokRunner(" ", READY_TIMEOUT));
    assertContains("binary", blankBinary.getMessage());
    IllegalArgumentException nullBinary =
        assertThrows(IllegalArgumentException.class, () -> new ZrokRunner(null, READY_TIMEOUT));
    assertContains("binary", nullBinary.getMessage());
    IllegalArgumentException zeroTimeout =
        assertThrows(IllegalArgumentException.class, () -> new ZrokRunner("zrok2", Duration.ZERO));
    assertContains("startupTimeout", zeroTimeout.getMessage());
    IllegalArgumentException negativeTimeout =
        assertThrows(
            IllegalArgumentException.class, () -> new ZrokRunner("zrok2", Duration.ofMillis(-1)));
    assertContains("startupTimeout", negativeTimeout.getMessage());
    assertThrows(IllegalArgumentException.class, () -> new ZrokRunner("zrok2", null));
  }

  private static void defaultCommandUsesZrok2Binary() {
    assertEquals(
        List.of("zrok2", "share", "public", "--headless", "http://127.0.0.1:8080"),
        new ZrokRunner().command(8080));
  }

  private static void runnerStartsZrokAndReturnsParsedEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path args = workspace.file("args");
      Path script =
          workspace.script(
              "zrok",
              "echo \"$@\" > '" + args + "'\n" + "echo '" + ENDPOINT + "'\n" + "exec sleep 300\n");
      ZrokRunner runner = new ZrokRunner(script.toString(), READY_TIMEOUT);
      try {
        TunnelEndpoint endpoint = runner.start(8080);
        assertEquals(new TunnelEndpoint(TunnelProvider.ZROK, ENDPOINT, Optional.empty()), endpoint);
        assertEquals(
            "share public --headless http://127.0.0.1:8080", Files.readString(args).strip());
        assertEquals(EndpointHealth.HEALTHY, runner.health());
        assertCapabilities(runner.capabilities());
      } finally {
        runner.stop();
      }
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerReportsHealthAsProcessLivesAndDies() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path die = workspace.file("die");
      Path script =
          workspace.script(
              "zrok",
              "echo '" + ENDPOINT + "'\nwhile [ ! -f '" + die + "' ]; do sleep 0.05; done\n");
      ZrokRunner runner = new ZrokRunner(script.toString(), READY_TIMEOUT);
      try {
        runner.start(3000);
        assertEquals(EndpointHealth.HEALTHY, runner.health());
        Files.writeString(die, "stop");
        assertTrue(
            waitUntil(() -> runner.health() == EndpointHealth.UNHEALTHY),
            "dead process reports unhealthy");
      } finally {
        runner.stop();
      }
    }
  }

  private static void runnerStopsProcessAndIsIdempotent() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("zrok", "echo '" + ENDPOINT + "'\nexec sleep 300\n");
      ZrokRunner runner = new ZrokRunner(script.toString(), READY_TIMEOUT);
      runner.start(3000);
      runner.stop();
      runner.stop();
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
      runner.start(3001);
      assertEquals(EndpointHealth.HEALTHY, runner.health());
      runner.stop();
    }
  }

  private static void runnerRejectsInvalidPortAndConcurrentStart() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("zrok", "echo '" + ENDPOINT + "'\nexec sleep 300\n");
      ZrokRunner runner = new ZrokRunner(script.toString(), READY_TIMEOUT);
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

  private static void runnerReportsMissingBinaryWithInstallHint() {
    String binary = "phone-router-no-such-zrok";
    ZrokRunner runner = new ZrokRunner(binary, Duration.ofSeconds(2));
    TunnelBinaryMissingException error =
        assertThrows(TunnelBinaryMissingException.class, () -> runner.start(8080));
    assertContains(binary, error.getMessage());
    assertContains("Install", error.getMessage());
    assertEquals(binary, error.command());
    assertEquals(EndpointHealth.UNKNOWN, runner.health());
  }

  private static void runnerRejectsProcessExitBeforeEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("zrok", "echo 'error: not enabled'\nexit 1\n");
      ZrokRunner runner = new ZrokRunner(script.toString(), Duration.ofSeconds(5));
      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));
      assertContains("exited", error.getMessage());
      assertContains("not enabled", error.getMessage());
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerTimesOutWhenNoEndpointArrives() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path pidFile = workspace.file("pid");
      Path script = workspace.script("zrok", "echo $$ > '" + pidFile + "'\nexec sleep 300\n");
      ZrokRunner runner = new ZrokRunner(script.toString(), Duration.ofMillis(300));
      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));
      assertContains("did not print", error.getMessage());
      assertTrue(waitUntil(() -> !pidAlive(pidFile)), "timed out process killed");
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void assertCapabilities(TunnelCapabilities capabilities) {
    assertEquals(Set.of(TunnelProtocol.HTTP), capabilities.protocols());
    assertEquals(AddressShape.PUBLIC_URL, capabilities.addressShape());
    assertEquals(Optional.empty(), capabilities.lifetime());
    assertTrue(!capabilities.expiryKnown(), "no fixed expiry");
    assertTrue(capabilities.interstitial(), "zrok may show interstitial on free tier");
    assertEquals(Set.of(TunnelAuth.ACCOUNT_TOKEN), capabilities.authModes());
    assertEquals(RunnerRequirement.binary("zrok2"), capabilities.runner());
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

  private static final class Workspace implements AutoCloseable {
    private final Path root;

    Workspace() throws IOException {
      root = Files.createTempDirectory("zrok-runner-test");
    }

    Path file(String name) {
      return root.resolve(name);
    }

    Path script(String name, String body) throws IOException {
      Path path = root.resolve(name);
      Files.writeString(path, "#!/bin/sh\n" + body, StandardCharsets.UTF_8);
      if (!path.toFile().setExecutable(true))
        throw new IOException("could not make executable: " + path);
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
              } catch (IOException e) {
                throw new UncheckedIOException(e);
              }
            });
      }
    }
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) return type.cast(error);
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart))
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual))
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
  }
}
