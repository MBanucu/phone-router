package dev.mbanucu.phonerouter.core.tunnel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** JVM tests for the process-runner abstraction, driven by fake shell scripts. */
public final class ProcessRunnerTest {
  private static final Duration READY_TIMEOUT = Duration.ofSeconds(10);

  public static void main(String[] args) throws Exception {
    spawnsParsesEndpointCapturesOutputAndKills();
    parsesEndpointFromStderr();
    reportsBinaryMissingState();
    restartsAfterUnexpectedDeath();
    failsWhenRestartsAreExhausted();
    boundsCapturedOutput();
    detectsDeathWhenGrandchildHoldsOutputPipe();
    stopKillsDescendants();
    failedProcessClearsEndpoint();
    parserExceptionDoesNotKillSupervision();
    validatesConfigAndLifecycle();
    System.out.println("PASS ProcessRunnerTest");
  }

  private static void spawnsParsesEndpointCapturesOutputAndKills() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path pidFile = workspace.file("pid");
      Path script =
          workspace.script(
              "tunnel.sh",
              "echo $$ > '"
                  + pidFile
                  + "'\n"
                  + "echo 'starting tunnel'\n"
                  + "echo 'https://fake.trycloudflare.com'\n"
                  + "exec sleep 300\n");
      ProcessRunner runner = runner(script, 0, Duration.ZERO);

      runner.start();

      assertTrue(runner.awaitReady(READY_TIMEOUT), "runner becomes ready");
      assertEquals(ProcessState.RUNNING, runner.state());
      assertEquals(Optional.of("https://fake.trycloudflare.com"), runner.endpoint());
      assertTrue(runner.output().contains("starting tunnel"), "captures output");
      long pid = Long.parseLong(Files.readString(pidFile).strip());

      runner.stop();

      assertEquals(ProcessState.STOPPED, runner.state());
      assertEquals(Optional.empty(), runner.endpoint());
      assertTrue(
          waitUntil(() -> !ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)),
          "killed process ends");
    }
  }

  private static void parsesEndpointFromStderr() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "stderr.sh", "echo 'https://stderr.trycloudflare.com' >&2\nexec sleep 300\n");
      ProcessRunner runner = runner(script, 0, Duration.ZERO);

      runner.start();

      assertTrue(runner.awaitReady(READY_TIMEOUT), "runner becomes ready");
      assertEquals(Optional.of("https://stderr.trycloudflare.com"), runner.endpoint());
      runner.stop();
    }
  }

  private static void reportsBinaryMissingState() {
    ProcessRunner runner =
        new ProcessRunner(
            new ProcessRunnerConfig(List.of("phone-router-no-such-binary"), 0, Duration.ZERO),
            line -> Optional.empty());

    runner.start();

    assertTrue(!runner.awaitReady(READY_TIMEOUT), "missing binary is not ready");
    assertEquals(ProcessState.BINARY_MISSING, runner.state());
    assertEquals(Optional.empty(), runner.endpoint());
    assertEquals(0, runner.restarts());
    runner.stop();
    assertEquals(ProcessState.STOPPED, runner.state());
  }

  private static void restartsAfterUnexpectedDeath() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path counter = workspace.file("counter");
      Path script =
          workspace.script(
              "restart.sh",
              "n=$(cat '"
                  + counter
                  + "' 2>/dev/null || echo 0)\n"
                  + "n=$((n + 1))\n"
                  + "echo \"$n\" > '"
                  + counter
                  + "'\n"
                  + "if [ \"$n\" -eq 1 ]; then\n"
                  + "  echo 'https://first.trycloudflare.com'\n"
                  + "  exit 1\n"
                  + "fi\n"
                  + "echo 'https://second.trycloudflare.com'\n"
                  + "exec sleep 300\n");
      ProcessRunner runner = runner(script, 2, Duration.ofMillis(20));

      runner.start();

      assertTrue(
          waitUntil(
              () -> Optional.of("https://second.trycloudflare.com").equals(runner.endpoint())),
          "runner restarts with a new endpoint");
      assertEquals(ProcessState.RUNNING, runner.state());
      assertEquals(1, runner.restarts());
      assertEquals("2", Files.readString(counter).strip());
      runner.stop();
    }
  }

  private static void failsWhenRestartsAreExhausted() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path counter = workspace.file("counter");
      Path script =
          workspace.script(
              "dies.sh",
              "n=$(cat '"
                  + counter
                  + "' 2>/dev/null || echo 0)\n"
                  + "n=$((n + 1))\n"
                  + "echo \"$n\" > '"
                  + counter
                  + "'\n"
                  + "echo 'tunnel died'\n"
                  + "exit 1\n");
      ProcessRunner runner =
          new ProcessRunner(
              new ProcessRunnerConfig(List.of("sh", script.toString()), 1, Duration.ofMillis(10)),
              line -> Optional.empty());

      runner.start();

      assertTrue(
          waitUntil(() -> runner.state() == ProcessState.FAILED),
          "runner fails when restarts are exhausted");
      assertEquals(1, runner.restarts());
      assertEquals("2", Files.readString(counter).strip());
      assertTrue(!runner.awaitReady(READY_TIMEOUT), "failed runner is not ready");
      runner.stop();
    }
  }

  private static void boundsCapturedOutput() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "chatty.sh",
              "i=1\n"
                  + "while [ \"$i\" -le 250 ]; do\n"
                  + "  echo \"line $i\"\n"
                  + "  i=$((i + 1))\n"
                  + "done\n"
                  + "echo 'https://capped.trycloudflare.com'\n"
                  + "exec sleep 300\n");
      ProcessRunner runner = runner(script, 0, Duration.ZERO);

      runner.start();

      assertTrue(runner.awaitReady(READY_TIMEOUT), "runner becomes ready");
      List<String> output = runner.output();
      assertEquals(200, output.size());
      assertEquals("line 52", output.get(0));
      assertEquals("https://capped.trycloudflare.com", output.get(199));
      runner.stop();
    }
  }

  private static void detectsDeathWhenGrandchildHoldsOutputPipe() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path childPid = workspace.file("child.pid");
      Path script =
          workspace.script(
              "grandchild-pipe.sh",
              "echo 'https://pipe.trycloudflare.com'\n"
                  + "sleep 300 &\n"
                  + "echo $! > '"
                  + childPid
                  + "'\n"
                  + "exit 1\n");
      ProcessRunner runner = runner(script, 0, Duration.ZERO);
      try {
        runner.start();

        assertTrue(
            waitUntil(() -> runner.state() == ProcessState.FAILED),
            "direct process exit is detected even while a grandchild holds the pipe");
        assertEquals(Optional.empty(), runner.endpoint());
      } finally {
        killPid(childPid);
        runner.stop();
      }
    }
  }

  private static void stopKillsDescendants() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path directPid = workspace.file("direct.pid");
      Path childPid = workspace.file("child.pid");
      Path script =
          workspace.script(
              "descendants.sh",
              "echo $$ > '"
                  + directPid
                  + "'\n"
                  + "echo 'https://tree.trycloudflare.com'\n"
                  + "sleep 300 &\n"
                  + "echo $! > '"
                  + childPid
                  + "'\n"
                  + "wait\n");
      ProcessRunner runner = runner(script, 0, Duration.ZERO);
      try {
        runner.start();
        assertTrue(runner.awaitReady(READY_TIMEOUT), "runner becomes ready");
        assertTrue(waitUntil(() -> readPid(childPid) > 0), "descendant pid file written");
        long direct = readPid(directPid);
        long child = readPid(childPid);
        assertTrue(direct > 0 && child > 0, "direct and descendant pid files written");
        assertTrue(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false), "child runs");

        runner.stop();

        assertTrue(
            waitUntil(() -> !ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false)),
            "stop kills the descendant process");
        assertTrue(
            waitUntil(() -> !ProcessHandle.of(direct).map(ProcessHandle::isAlive).orElse(false)),
            "stop kills the direct process");
      } finally {
        killPid(childPid);
        runner.stop();
      }
    }
  }

  private static void failedProcessClearsEndpoint() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "dies-after-endpoint.sh",
              "echo 'https://short.trycloudflare.com'\nsleep 0.05\nexit 1\n");
      ProcessRunner runner = runner(script, 0, Duration.ZERO);
      try {
        runner.start();

        assertTrue(
            waitUntil(() -> runner.state() == ProcessState.FAILED), "dead process turns failed");
        assertEquals(Optional.empty(), runner.endpoint());
      } finally {
        runner.stop();
      }
    }
  }

  private static void parserExceptionDoesNotKillSupervision() throws IOException {
    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script(
              "parse-error.sh",
              "echo 'hostile line'\n"
                  + "echo 'https://valid.trycloudflare.com'\n"
                  + "exec sleep 300\n");
      ProcessRunner runner =
          new ProcessRunner(
              new ProcessRunnerConfig(List.of("sh", script.toString()), 0, Duration.ZERO),
              line -> {
                if (line.contains("hostile")) {
                  throw new IllegalStateException("hostile parser overflow");
                }
                return line.contains("trycloudflare.com")
                    ? Optional.of(line.strip())
                    : Optional.empty();
              });
      try {
        runner.start();

        assertTrue(runner.awaitReady(READY_TIMEOUT), "supervisor survives a parser exception");
        assertEquals(Optional.of("https://valid.trycloudflare.com"), runner.endpoint());
      } finally {
        runner.stop();
      }
    }
  }

  private static long readPid(Path pidFile) {
    try {
      return Long.parseLong(Files.readString(pidFile).strip());
    } catch (IOException | RuntimeException missingOrIncomplete) {
      return -1L;
    }
  }

  private static void killPid(Path pidFile) {
    long pid = readPid(pidFile);
    if (pid > 0) {
      ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
    }
  }

  private static void validatesConfigAndLifecycle() throws IOException {
    IllegalArgumentException nullCommand =
        assertThrows(
            IllegalArgumentException.class, () -> new ProcessRunnerConfig(null, 0, Duration.ZERO));
    assertContains("command", nullCommand.getMessage());

    assertThrows(
        IllegalArgumentException.class, () -> new ProcessRunnerConfig(List.of(), 0, Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ProcessRunnerConfig(List.of("sh", " "), 0, Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ProcessRunnerConfig(Arrays.asList("sh", null), 0, Duration.ZERO));

    IllegalArgumentException negativeRestarts =
        assertThrows(
            IllegalArgumentException.class,
            () -> new ProcessRunnerConfig(List.of("sh"), -1, Duration.ZERO));
    assertContains("maxRestarts", negativeRestarts.getMessage());

    IllegalArgumentException nullDelay =
        assertThrows(
            IllegalArgumentException.class, () -> new ProcessRunnerConfig(List.of("sh"), 0, null));
    assertContains("restartDelay", nullDelay.getMessage());

    IllegalArgumentException negativeDelay =
        assertThrows(
            IllegalArgumentException.class,
            () -> new ProcessRunnerConfig(List.of("sh"), 0, Duration.ofMillis(-1)));
    assertContains("restartDelay", negativeDelay.getMessage());

    ProcessRunnerConfig config = new ProcessRunnerConfig(List.of("sh"), 0, Duration.ZERO);
    IllegalArgumentException nullParser =
        assertThrows(IllegalArgumentException.class, () -> new ProcessRunner(config, null));
    assertContains("parser", nullParser.getMessage());

    try (Workspace workspace = new Workspace()) {
      Path script =
          workspace.script("idle.sh", "echo 'https://idle.trycloudflare.com'\nexec sleep 300\n");
      ProcessRunner runner = runner(script, 0, Duration.ZERO);

      assertEquals(ProcessState.STOPPED, runner.state());
      runner.stop();

      runner.start();
      assertTrue(runner.awaitReady(READY_TIMEOUT), "runner becomes ready");
      assertThrows(IllegalStateException.class, runner::start);
      runner.stop();
      assertEquals(ProcessState.STOPPED, runner.state());

      IllegalArgumentException nullTimeout =
          assertThrows(IllegalArgumentException.class, () -> runner.awaitReady(null));
      assertContains("timeout", nullTimeout.getMessage());
      IllegalArgumentException negativeTimeout =
          assertThrows(
              IllegalArgumentException.class, () -> runner.awaitReady(Duration.ofMillis(-1)));
      assertContains("timeout", negativeTimeout.getMessage());
    }
  }

  private static ProcessRunner runner(Path script, int maxRestarts, Duration restartDelay) {
    return new ProcessRunner(
        new ProcessRunnerConfig(List.of("sh", script.toString()), maxRestarts, restartDelay),
        line -> line.contains("trycloudflare.com") ? Optional.of(line.strip()) : Optional.empty());
  }

  private static boolean waitUntil(BooleanSupplier condition) {
    long deadline = System.nanoTime() + READY_TIMEOUT.toNanos();
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) {
        return true;
      }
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
      root = Files.createTempDirectory("process-runner-test");
    }

    Path file(String name) {
      return root.resolve(name);
    }

    Path script(String name, String body) throws IOException {
      Path path = root.resolve(name);
      Files.writeString(path, "#!/bin/sh\n" + body, StandardCharsets.UTF_8);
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
