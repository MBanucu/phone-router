package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Shared lifecycle for ssh -R tunnel runners: one {@link ProcessRunner} with no restarts, endpoint
 * expiry from an injected clock, health from process state, idempotent stop, pinned app-private
 * known_hosts options, and fail-fast startup errors.
 */
abstract class SshTunnelRunner implements TunnelProviderPlugin {
  private static final String INSTALL_HINT =
      "Install OpenSSH and retry (Termux: pkg install openssh)";

  private final String label;
  private final String sshBinary;
  private final LongSupplier clock;
  private final Duration startupTimeout;
  private final EndpointParser parser;
  private final Path knownHostsFile;
  private ProcessRunner process;

  SshTunnelRunner(
      String label,
      String sshBinary,
      LongSupplier clock,
      Duration startupTimeout,
      EndpointParser parser,
      Path knownHostsFile) {
    if (label == null || label.isBlank()) {
      throw new IllegalArgumentException("label must not be blank");
    }
    String binary = Objects.requireNonNull(sshBinary, "sshBinary");
    if (binary.isBlank()) {
      throw new IllegalArgumentException("sshBinary must not be blank");
    }
    Duration timeout = Objects.requireNonNull(startupTimeout, "startupTimeout");
    if (timeout.toMillis() <= 0) {
      throw new IllegalArgumentException("startupTimeout must be positive: " + timeout);
    }
    this.label = label;
    this.sshBinary = binary;
    this.clock = Objects.requireNonNull(clock, "clock");
    this.startupTimeout = timeout;
    this.parser = Objects.requireNonNull(parser, "parser");
    this.knownHostsFile = Objects.requireNonNull(knownHostsFile, "knownHostsFile");
  }

  static Path defaultKnownHostsFile() {
    String home = System.getProperty("user.home");
    Path base = Path.of(home == null || home.isBlank() ? "." : home);
    return base.resolve(".phone-router").resolve("ssh").resolve("known_hosts");
  }

  /** ssh arguments after the shared options, including the remote forward and destination host. */
  abstract List<String> sshArguments(int localPort);

  /** Fixed endpoint lifetime, or empty when the provider publishes none. */
  abstract Optional<Duration> lifetime();

  @Override
  public synchronized TunnelEndpoint start(int localPort) {
    requirePort(localPort);
    if (process != null) {
      throw new IllegalStateException(label + " tunnel is already running");
    }
    prepareKnownHostsDirectory();
    ProcessRunner started =
        new ProcessRunner(new ProcessRunnerConfig(command(localPort), 0, Duration.ZERO), parser);
    started.start();
    if (!started.awaitReady(startupTimeout)) {
      throw startFailure(started);
    }
    process = started;
    Optional<Long> expiresAt = lifetime().map(running -> clock.getAsLong() + running.toMillis());
    return new TunnelEndpoint(id(), started.endpoint().orElseThrow(), expiresAt);
  }

  @Override
  public synchronized EndpointHealth health() {
    if (process == null) {
      return EndpointHealth.UNKNOWN;
    }
    return switch (process.state()) {
      case RUNNING -> EndpointHealth.HEALTHY;
      case FAILED, BINARY_MISSING -> EndpointHealth.UNHEALTHY;
      case STARTING, STOPPED -> EndpointHealth.UNKNOWN;
    };
  }

  @Override
  public synchronized void stop() {
    if (process == null) {
      return;
    }
    ProcessRunner running = process;
    process = null;
    running.stop();
  }

  List<String> command(int localPort) {
    List<String> command = new ArrayList<>();
    command.add(sshBinary);
    command.addAll(sharedOptions());
    command.addAll(sshArguments(localPort));
    return List.copyOf(command);
  }

  private List<String> sharedOptions() {
    return List.of(
        "-o",
        "ExitOnForwardFailure=yes",
        "-o",
        "StrictHostKeyChecking=accept-new",
        "-o",
        "UserKnownHostsFile=" + knownHostsFile,
        "-o",
        "GlobalKnownHostsFile=/dev/null",
        "-o",
        "ServerAliveInterval=30");
  }

  private void prepareKnownHostsDirectory() {
    Path parent = knownHostsFile.toAbsolutePath().getParent();
    if (parent == null) {
      return;
    }
    try {
      Files.createDirectories(parent);
    } catch (IOException error) {
      throw new IllegalStateException("cannot create ssh known_hosts directory: " + parent, error);
    }
  }

  private RuntimeException startFailure(ProcessRunner runner) {
    ProcessState state = runner.state();
    String output = String.join(" | ", runner.output());
    runner.stop();
    if (state == ProcessState.BINARY_MISSING) {
      return new TunnelBinaryMissingException(sshBinary, INSTALL_HINT);
    }
    if (state == ProcessState.STARTING) {
      return new TunnelStartupException(
          withOutput(
              label
                  + " tunnel did not print a public endpoint within "
                  + startupTimeout.toMillis()
                  + "ms",
              output));
    }
    return new TunnelStartupException(
        withOutput(label + " tunnel ended without printing a public endpoint", output));
  }

  private static String withOutput(String message, String output) {
    return output.isBlank() ? message : message + ": " + output;
  }

  private static void requirePort(int localPort) {
    if (localPort < 1 || localPort > 65535) {
      throw new IllegalArgumentException("localPort must be between 1 and 65535: " + localPort);
    }
  }
}
