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
 * localhost.run ssh -R tunnel provider: runs an anonymous {@code nokey@localhost.run} reverse
 * tunnel through {@link ProcessRunner} and parses the printed {@code *.lhr.life} endpoint.
 */
public final class LocalhostRunRunner extends SshTunnelRunner {
  private static final String LABEL = "localhost.run";
  private static final String SSH_BINARY = "ssh";
  private static final String TUNNEL_DESTINATION = "nokey@localhost.run";
  private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(30);
  private static final TunnelCapabilities CAPABILITIES =
      new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP),
          AddressShape.PUBLIC_URL,
          Optional.empty(),
          false,
          false,
          Set.of(TunnelAuth.SSH_KEY),
          RunnerRequirement.ssh(),
          "no signup, rotating lhr.life domains, shared bandwidth");

  public LocalhostRunRunner() {
    this(SSH_BINARY, System::currentTimeMillis, DEFAULT_STARTUP_TIMEOUT, defaultKnownHostsFile());
  }

  public LocalhostRunRunner(LongSupplier clock) {
    this(SSH_BINARY, clock, DEFAULT_STARTUP_TIMEOUT, defaultKnownHostsFile());
  }

  public LocalhostRunRunner(Path knownHostsFile) {
    this(SSH_BINARY, System::currentTimeMillis, DEFAULT_STARTUP_TIMEOUT, knownHostsFile);
  }

  LocalhostRunRunner(String sshBinary, LongSupplier clock, Duration startupTimeout) {
    this(sshBinary, clock, startupTimeout, defaultKnownHostsFile());
  }

  LocalhostRunRunner(
      String sshBinary, LongSupplier clock, Duration startupTimeout, Path knownHostsFile) {
    super(
        LABEL,
        sshBinary,
        clock,
        startupTimeout,
        LocalhostRunOutputParser::findEndpoint,
        knownHostsFile);
  }

  @Override
  public TunnelProvider id() {
    return TunnelProvider.LOCALHOST_RUN;
  }

  @Override
  public TunnelCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  List<String> sshArguments(int localPort) {
    return List.of("-T", "-o", "BatchMode=yes", "-R80:localhost:" + localPort, TUNNEL_DESTINATION);
  }

  @Override
  Optional<Duration> lifetime() {
    return Optional.empty();
  }
}
