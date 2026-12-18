package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Shared lifecycle for binary-backed tunnel runners: one {@link ProcessRunner} with no restarts,
 * fail-fast startup errors, health from process state and idempotent stop.
 */
abstract class ProcessTunnelRunner implements TunnelProviderPlugin {
  private static final int OUTPUT_TAIL_LINES = 10;

  private final String label;
  private final String binary;
  private final String installHint;
  private final String endpointName;
  private final Duration startupTimeout;
  private final EndpointParser parser;
  private ProcessRunner process;

  ProcessTunnelRunner(
      String label,
      String binary,
      String installHint,
      String endpointName,
      Duration startupTimeout,
      EndpointParser parser) {
    if (label == null || label.isBlank()) {
      throw new IllegalArgumentException("label must not be blank");
    }
    if (binary == null || binary.isBlank()) {
      throw new IllegalArgumentException("binary must not be blank");
    }
    if (installHint == null || installHint.isBlank()) {
      throw new IllegalArgumentException("installHint must not be blank");
    }
    if (endpointName == null || endpointName.isBlank()) {
      throw new IllegalArgumentException("endpointName must not be blank");
    }
    if (startupTimeout == null || startupTimeout.isZero() || startupTimeout.isNegative()) {
      throw new IllegalArgumentException("startupTimeout must be positive");
    }
    this.label = label.strip();
    this.binary = binary.strip();
    this.installHint = installHint;
    this.endpointName = endpointName;
    this.startupTimeout = startupTimeout;
    this.parser = Objects.requireNonNull(parser, "parser");
  }

  abstract List<String> command(int localPort);

  final String binary() {
    return binary;
  }

  @Override
  public synchronized TunnelEndpoint start(int localPort) {
    requirePort(localPort);
    if (process != null) {
      throw new IllegalStateException(label + " tunnel is already running");
    }
    ProcessRunner started =
        new ProcessRunner(new ProcessRunnerConfig(command(localPort), 0, Duration.ZERO), parser);
    started.start();
    if (!started.awaitReady(startupTimeout)) {
      throw startFailure(started);
    }
    process = started;
    return new TunnelEndpoint(id(), started.endpoint().orElseThrow(), Optional.empty());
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

  private RuntimeException startFailure(ProcessRunner runner) {
    ProcessState state = runner.state();
    String outputTail = outputTail(runner.output());
    runner.stop();
    if (state == ProcessState.BINARY_MISSING) {
      return new TunnelBinaryMissingException(binary, installHint);
    }
    String reason =
        state == ProcessState.STARTING
            ? "did not print a " + endpointName + " endpoint within " + startupTimeout
            : "exited before printing a " + endpointName + " endpoint";
    return new TunnelStartupException(label + " " + reason + outputTail);
  }

  private static String outputTail(List<String> output) {
    if (output.isEmpty()) {
      return "";
    }
    List<String> tail =
        output.subList(Math.max(0, output.size() - OUTPUT_TAIL_LINES), output.size());
    return "; last output: " + String.join(" | ", tail);
  }

  private static void requirePort(int localPort) {
    if (localPort < 1 || localPort > 65535) {
      throw new IllegalArgumentException("localPort must be between 1 and 65535: " + localPort);
    }
  }
}
