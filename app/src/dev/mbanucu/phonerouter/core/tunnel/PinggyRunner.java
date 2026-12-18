package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Pinggy ssh -R tunnel provider: runs an ssh reverse tunnel to free.pinggy.io through the shared
 * {@link SshTunnelRunner} lifecycle and parses the public endpoint Pinggy prints. Free tunnels last
 * 60 minutes.
 */
public final class PinggyRunner extends SshTunnelRunner {
  private static final Duration LIFETIME = Duration.ofMinutes(60);
  private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(30);
  private static final String SSH_BINARY = "ssh";
  private static final String PINGGY_HOST = "free.pinggy.io";
  private static final String TCP_DESTINATION = "tcp@" + PINGGY_HOST;

  private final TunnelProtocol protocol;

  public static PinggyRunner http(LongSupplier clock) {
    return http(clock, defaultKnownHostsFile());
  }

  public static PinggyRunner http(LongSupplier clock, Path knownHostsFile) {
    return new PinggyRunner(
        TunnelProtocol.HTTP, SSH_BINARY, clock, DEFAULT_STARTUP_TIMEOUT, knownHostsFile);
  }

  public static PinggyRunner tcp(LongSupplier clock) {
    return tcp(clock, defaultKnownHostsFile());
  }

  public static PinggyRunner tcp(LongSupplier clock, Path knownHostsFile) {
    return new PinggyRunner(
        TunnelProtocol.TCP, SSH_BINARY, clock, DEFAULT_STARTUP_TIMEOUT, knownHostsFile);
  }

  PinggyRunner(
      TunnelProtocol protocol, String sshBinary, LongSupplier clock, Duration startupTimeout) {
    this(protocol, sshBinary, clock, startupTimeout, defaultKnownHostsFile());
  }

  PinggyRunner(
      TunnelProtocol protocol,
      String sshBinary,
      LongSupplier clock,
      Duration startupTimeout,
      Path knownHostsFile) {
    super(
        "pinggy",
        sshBinary,
        clock,
        startupTimeout,
        PinggyOutputParser::findEndpoint,
        knownHostsFile);
    if (protocol != TunnelProtocol.HTTP && protocol != TunnelProtocol.TCP) {
      throw new IllegalArgumentException("Pinggy supports only HTTP or TCP tunnels: " + protocol);
    }
    this.protocol = protocol;
  }

  @Override
  public TunnelProvider id() {
    return TunnelProvider.PINGGY;
  }

  @Override
  public TunnelCapabilities capabilities() {
    return new TunnelCapabilities(
        EnumSet.of(protocol),
        AddressShape.PUBLIC_URL,
        Optional.of(LIFETIME),
        true,
        true,
        Set.of(TunnelAuth.SSH_KEY),
        RunnerRequirement.ssh(),
        "60 min free, screening page");
  }

  @Override
  List<String> sshArguments(int localPort) {
    String destination = protocol == TunnelProtocol.TCP ? TCP_DESTINATION : PINGGY_HOST;
    return List.of(
        "-p", "443", "-T", "-o", "BatchMode=yes", "-R0:localhost:" + localPort, destination);
  }

  @Override
  Optional<Duration> lifetime() {
    return Optional.of(LIFETIME);
  }
}
