package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Pinggy ssh -R tunnel provider: runs an ssh reverse tunnel to free.pinggy.io through {@link
 * ProcessRunner} and parses the public endpoint Pinggy prints. Free tunnels last 60 minutes.
 */
public final class PinggyRunner implements TunnelProviderPlugin {
  private static final Duration LIFETIME = Duration.ofMinutes(60);
  private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(30);
  private static final String SSH_BINARY = "ssh";
  private static final String PINGGY_HOST = "free.pinggy.io";
  private static final String TCP_DESTINATION = "tcp@" + PINGGY_HOST;
  private static final TunnelCapabilities CAPABILITIES =
      new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP, TunnelProtocol.TCP),
          AddressShape.PUBLIC_URL,
          Optional.of(LIFETIME),
          true,
          true,
          Set.of(TunnelAuth.SSH_KEY),
          RunnerRequirement.ssh(),
          "60 min free, screening page");

  private final TunnelProtocol protocol;
  private final String sshBinary;
  private final LongSupplier clock;
  private final Duration startupTimeout;
  private ProcessRunner process;

  public static PinggyRunner http(LongSupplier clock) {
    return new PinggyRunner(TunnelProtocol.HTTP, SSH_BINARY, clock, DEFAULT_STARTUP_TIMEOUT);
  }

  public static PinggyRunner tcp(LongSupplier clock) {
    return new PinggyRunner(TunnelProtocol.TCP, SSH_BINARY, clock, DEFAULT_STARTUP_TIMEOUT);
  }

  PinggyRunner(
      TunnelProtocol protocol, String sshBinary, LongSupplier clock, Duration startupTimeout) {
    if (protocol != TunnelProtocol.HTTP && protocol != TunnelProtocol.TCP) {
      throw new IllegalArgumentException("Pinggy supports only HTTP or TCP tunnels: " + protocol);
    }
    String binary = Objects.requireNonNull(sshBinary, "sshBinary");
    if (binary.isBlank()) {
      throw new IllegalArgumentException("sshBinary must not be blank");
    }
    this.protocol = protocol;
    this.sshBinary = binary;
    this.clock = Objects.requireNonNull(clock, "clock");
    Duration timeout = Objects.requireNonNull(startupTimeout, "startupTimeout");
    if (timeout.toMillis() <= 0) {
      throw new IllegalArgumentException("startupTimeout must be positive: " + timeout);
    }
    this.startupTimeout = timeout;
  }

  @Override
  public TunnelProvider id() {
    return TunnelProvider.PINGGY;
  }

  @Override
  public TunnelCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public TunnelEndpoint start(int localPort) {
    requirePort(localPort);
    if (process != null) {
      throw new IllegalStateException("pinggy tunnel is already running");
    }
    ProcessRunner started =
        new ProcessRunner(
            new ProcessRunnerConfig(command(localPort), 0, Duration.ZERO),
            PinggyOutputParser::findEndpoint);
    started.start();
    if (!started.awaitReady(startupTimeout)) {
      throw startFailure(started);
    }
    Optional<String> address = started.endpoint();
    if (address.isEmpty()) {
      started.stop();
      throw new IllegalStateException("pinggy tunnel stopped before its endpoint was available");
    }
    process = started;
    long expiresAt = clock.getAsLong() + LIFETIME.toMillis();
    return new TunnelEndpoint(TunnelProvider.PINGGY, address.get(), Optional.of(expiresAt));
  }

  @Override
  public EndpointHealth health() {
    if (process == null) {
      return EndpointHealth.UNKNOWN;
    }
    return process.state() == ProcessState.RUNNING
        ? EndpointHealth.HEALTHY
        : EndpointHealth.UNHEALTHY;
  }

  @Override
  public void stop() {
    if (process == null) {
      return;
    }
    process.stop();
    process = null;
  }

  List<String> command(int localPort) {
    String destination = protocol == TunnelProtocol.TCP ? TCP_DESTINATION : PINGGY_HOST;
    return List.of(
        sshBinary,
        "-p",
        "443",
        "-T",
        "-o",
        "BatchMode=yes",
        "-o",
        "StrictHostKeyChecking=accept-new",
        "-o",
        "ServerAliveInterval=30",
        "-R0:localhost:" + localPort,
        destination);
  }

  private IllegalStateException startFailure(ProcessRunner runner) {
    ProcessState state = runner.state();
    String output = String.join(" | ", runner.output());
    runner.stop();
    if (state == ProcessState.BINARY_MISSING) {
      return new IllegalStateException(
          "cannot start ssh for pinggy: '" + sshBinary + "' binary not found");
    }
    if (state == ProcessState.STARTING) {
      return new IllegalStateException(
          withOutput(
              "pinggy tunnel did not print a public endpoint within "
                  + startupTimeout.toMillis()
                  + "ms",
              output));
    }
    return new IllegalStateException(
        withOutput("pinggy tunnel ended without printing a public endpoint", output));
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
