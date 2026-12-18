package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Runs the local cloudflared binary as a Cloudflare Quick tunnel provider plugin. */
public final class CloudflaredRunner implements TunnelProviderPlugin {
  private static final String BINARY = "cloudflared";
  private static final String INSTALL_HINT =
      "Install cloudflared and retry (Termux: pkg install cloudflared; other systems: "
          + "https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/)";
  private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(30);
  private static final int OUTPUT_TAIL_LINES = 10;

  private final String binary;
  private final Duration startupTimeout;
  private final TryCloudflareEndpointParser parser = new TryCloudflareEndpointParser();

  private ProcessRunner processRunner;

  public CloudflaredRunner() {
    this(BINARY, DEFAULT_STARTUP_TIMEOUT);
  }

  public CloudflaredRunner(String binary, Duration startupTimeout) {
    if (binary == null || binary.isBlank()) {
      throw new IllegalArgumentException("binary must not be blank");
    }
    if (startupTimeout == null || startupTimeout.isZero() || startupTimeout.isNegative()) {
      throw new IllegalArgumentException("startupTimeout must be positive");
    }
    this.binary = binary.strip();
    this.startupTimeout = startupTimeout;
  }

  @Override
  public TunnelProvider id() {
    return TunnelProvider.CLOUDFLARE_QUICK;
  }

  @Override
  public TunnelCapabilities capabilities() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP),
        AddressShape.PUBLIC_URL,
        Optional.empty(),
        false,
        false,
        Set.of(TunnelAuth.NONE),
        RunnerRequirement.binary(BINARY),
        "no account, random trycloudflare.com name, HTTP+WS, no SSE");
  }

  @Override
  public synchronized TunnelEndpoint start(int localPort) {
    if (localPort < 1 || localPort > 65535) {
      throw new IllegalArgumentException("localPort must be between 1 and 65535: " + localPort);
    }
    if (processRunner != null) {
      throw new IllegalStateException("cloudflared tunnel is already running");
    }
    ProcessRunner runner = new ProcessRunner(config(localPort), parser);
    processRunner = runner;
    runner.start();
    if (!runner.awaitReady(startupTimeout)) {
      ProcessState state = runner.state();
      String outputTail = outputTail(runner.output());
      stop();
      if (state == ProcessState.BINARY_MISSING) {
        throw new TunnelBinaryMissingException(binary, INSTALL_HINT);
      }
      String reason =
          state == ProcessState.STARTING
              ? "did not print a trycloudflare.com endpoint within " + startupTimeout
              : "exited before printing a trycloudflare.com endpoint";
      throw new TunnelStartupException("cloudflared " + reason + outputTail);
    }
    String address = runner.endpoint().orElseThrow();
    return new TunnelEndpoint(id(), address, Optional.empty());
  }

  @Override
  public synchronized EndpointHealth health() {
    if (processRunner == null) {
      return EndpointHealth.UNKNOWN;
    }
    return switch (processRunner.state()) {
      case RUNNING -> EndpointHealth.HEALTHY;
      case FAILED, BINARY_MISSING -> EndpointHealth.UNHEALTHY;
      case STARTING, STOPPED -> EndpointHealth.UNKNOWN;
    };
  }

  @Override
  public synchronized void stop() {
    if (processRunner == null) {
      return;
    }
    ProcessRunner running = processRunner;
    processRunner = null;
    running.stop();
  }

  private ProcessRunnerConfig config(int localPort) {
    return new ProcessRunnerConfig(command(localPort), 0, Duration.ZERO);
  }

  private List<String> command(int localPort) {
    return List.of(binary, "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:" + localPort);
  }

  private static String outputTail(List<String> output) {
    if (output.isEmpty()) {
      return "";
    }
    List<String> tail =
        output.subList(Math.max(0, output.size() - OUTPUT_TAIL_LINES), output.size());
    return "; last output: " + String.join(" | ", tail);
  }
}
