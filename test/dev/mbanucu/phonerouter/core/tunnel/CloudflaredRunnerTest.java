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
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** JVM tests for the cloudflared runner and its trycloudflare.com endpoint parser. */
public final class CloudflaredRunnerTest {
  private static final String ENDPOINT = "https://quiet-cloud-words.trycloudflare.com";
  private static final Duration READY_TIMEOUT = Duration.ofSeconds(10);

  public static void main(String[] args) throws Exception {
    parserExtractsTryCloudflareEndpointFromBanner();
    parserRejectsLookalikeHostsAndSchemes();
    runnerStartsCloudflaredAndReturnsParsedEndpoint();
    runnerReportsHealthAsProcessLivesAndDies();
    runnerStopsProcessAndIsIdempotent();
    runnerRejectsInvalidPortAndConcurrentStart();
    runnerReportsMissingBinaryWithInstallHint();
    runnerRejectsProcessExitBeforeEndpoint();
    runnerTimesOutWhenNoEndpointArrives();
    runnerRejectsInvalidConstruction();
    System.out.println("PASS CloudflaredRunnerTest");
  }

  private static void parserExtractsTryCloudflareEndpointFromBanner() {
    TryCloudflareEndpointParser parser = new TryCloudflareEndpointParser();
    String[] banner = {
      "2026-12-18T10:00:00Z INF Thank you for trying Cloudflare Tunnel.",
      "2026-12-18T10:00:00Z INF |  Your quick Tunnel has been created! Visit it at:              "
          + " |",
      "2026-12-18T10:00:00Z INF |  " + ENDPOINT + "   |",
      "2026-12-18T10:00:00Z INF +----------------------------------------------------------------+"
    };
    Optional<String> found = Optional.empty();
    for (String line : banner) {
      Optional<String> parsed = parser.endpointIn(line);
      if (parsed.isPresent()) {
        found = parsed;
      }
    }

    assertEquals(Optional.of(ENDPOINT), found);
    assertEquals(Optional.of(ENDPOINT), parser.endpointIn("ready at " + ENDPOINT + " now"));
  }

  private static void parserRejectsLookalikeHostsAndSchemes() {
    TryCloudflareEndpointParser parser = new TryCloudflareEndpointParser();

    assertEquals(Optional.empty(), parser.endpointIn("http://quiet-cloud.trycloudflare.com"));
    assertEquals(
        Optional.empty(), parser.endpointIn("https://quiet-cloud.trycloudflare.com.evil.example"));
    assertEquals(Optional.empty(), parser.endpointIn("https://a.b.trycloudflare.com"));
    assertEquals(
        Optional.empty(),
        parser.endpointIn("https://redirect.example/?to=https://quiet-cloud.trycloudflare.com"));
    assertEquals(Optional.empty(), parser.endpointIn("https://-bad.trycloudflare.com"));
    assertEquals(Optional.empty(), parser.endpointIn("https://bad-.trycloudflare.com"));
    assertEquals(Optional.empty(), parser.endpointIn("starting tunnel"));
    assertEquals(Optional.empty(), parser.endpointIn(""));
    assertThrows(IllegalArgumentException.class, () -> parser.endpointIn(null));
  }

  private static void runnerStartsCloudflaredAndReturnsParsedEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path args = workspace.file("args");
      Path script =
          workspace.script(
              "cloudflared",
              "echo \"$@\" > '"
                  + args
                  + "'\n"
                  + "echo 'INF |  "
                  + ENDPOINT
                  + "  |'\n"
                  + "exec sleep 300\n");
      CloudflaredRunner runner = new CloudflaredRunner(script.toString(), READY_TIMEOUT);
      try {
        TunnelEndpoint endpoint = runner.start(8080);

        assertEquals(
            new TunnelEndpoint(TunnelProvider.CLOUDFLARE_QUICK, ENDPOINT, Optional.empty()),
            endpoint);
        assertEquals(
            "tunnel --no-autoupdate --url http://127.0.0.1:8080", Files.readString(args).strip());
        assertEquals(EndpointHealth.HEALTHY, runner.health());
        assertCapabilities(new CloudflaredRunner().capabilities());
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
              "cloudflared",
              "echo '" + ENDPOINT + "'\n" + "while [ ! -f '" + die + "' ]; do sleep 0.05; done\n");
      CloudflaredRunner runner = new CloudflaredRunner(script.toString(), READY_TIMEOUT);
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
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerStopsProcessAndIsIdempotent() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("cloudflared", "echo '" + ENDPOINT + "'\nexec sleep 300\n");
      CloudflaredRunner runner = new CloudflaredRunner(script.toString(), READY_TIMEOUT);
      assertEquals(EndpointHealth.UNKNOWN, runner.health());

      runner.start(3000);
      runner.stop();
      assertEquals(EndpointHealth.UNKNOWN, runner.health());

      runner.stop();
      assertEquals(EndpointHealth.UNKNOWN, runner.health());

      runner.start(3001);
      assertEquals(EndpointHealth.HEALTHY, runner.health());
      runner.stop();
    }
  }

  private static void runnerRejectsInvalidPortAndConcurrentStart() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("cloudflared", "echo '" + ENDPOINT + "'\nexec sleep 300\n");
      CloudflaredRunner runner = new CloudflaredRunner(script.toString(), READY_TIMEOUT);

      IllegalArgumentException low =
          assertThrows(IllegalArgumentException.class, () -> runner.start(0));
      assertContains("localPort", low.getMessage());
      assertThrows(IllegalArgumentException.class, () -> runner.start(70000));

      try {
        runner.start(8080);
        IllegalStateException running =
            assertThrows(IllegalStateException.class, () -> runner.start(8081));
        assertContains("already running", running.getMessage());
      } finally {
        runner.stop();
      }
    }
  }

  private static void runnerReportsMissingBinaryWithInstallHint() {
    String binary = "phone-router-no-such-cloudflared";
    CloudflaredRunner runner = new CloudflaredRunner(binary, Duration.ofSeconds(2));

    TunnelBinaryMissingException error =
        assertThrows(TunnelBinaryMissingException.class, () -> runner.start(8080));

    assertContains(binary, error.getMessage());
    assertContains("Install", error.getMessage());
    assertContains("pkg install cloudflared", error.getMessage());
    assertEquals(binary, error.command());
    assertEquals(EndpointHealth.UNKNOWN, runner.health());
  }

  private static void runnerRejectsProcessExitBeforeEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("cloudflared", "echo 'ERR failed to authenticate tunnel'\nexit 1\n");
      CloudflaredRunner runner = new CloudflaredRunner(script.toString(), Duration.ofSeconds(5));

      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));

      assertContains("exited", error.getMessage());
      assertContains("failed to authenticate tunnel", error.getMessage());
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerTimesOutWhenNoEndpointArrives() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script = workspace.script("cloudflared", "exec sleep 30\n");
      CloudflaredRunner runner = new CloudflaredRunner(script.toString(), Duration.ofMillis(200));

      TunnelStartupException error =
          assertThrows(TunnelStartupException.class, () -> runner.start(8080));

      assertContains("did not print", error.getMessage());
      assertContains("trycloudflare.com", error.getMessage());
      assertEquals(EndpointHealth.UNKNOWN, runner.health());
    }
  }

  private static void runnerRejectsInvalidConstruction() {
    IllegalArgumentException blankBinary =
        assertThrows(
            IllegalArgumentException.class, () -> new CloudflaredRunner(" ", READY_TIMEOUT));
    assertContains("binary", blankBinary.getMessage());
    assertThrows(IllegalArgumentException.class, () -> new CloudflaredRunner("cloudflared", null));
    assertThrows(
        IllegalArgumentException.class, () -> new CloudflaredRunner("cloudflared", Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CloudflaredRunner("cloudflared", Duration.ofMillis(-1)));
  }

  private static void assertCapabilities(TunnelCapabilities capabilities) {
    assertEquals(Set.of(TunnelProtocol.HTTP), capabilities.protocols());
    assertEquals(AddressShape.PUBLIC_URL, capabilities.addressShape());
    assertEquals(Optional.empty(), capabilities.lifetime());
    assertTrue(!capabilities.expiryKnown(), "quick tunnel expiry is not fixed");
    assertTrue(!capabilities.interstitial(), "no browser interstitial");
    assertEquals(Set.of(TunnelAuth.NONE), capabilities.authModes());
    assertEquals(RunnerRequirement.binary("cloudflared"), capabilities.runner());
    assertTrue(!capabilities.quotaNotes().isBlank(), "quota notes describe provider terms");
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
      root = Files.createTempDirectory("cloudflared-runner-test");
    }

    Path file(String name) {
      return root.resolve(name);
    }

    Path script(String name, String body) throws IOException {
      Path path = root.resolve(name);
      Files.writeString(path, "#!/bin/sh\n" + body, StandardCharsets.UTF_8);
      if (!path.toFile().setExecutable(true)) {
        throw new IOException("could not make script executable: " + path);
      }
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
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
