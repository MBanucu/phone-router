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
 * Serveo ssh -R tunnel provider: runs a reverse tunnel to serveo.net through {@link ProcessRunner}
 * and parses the printed anonymous endpoint. Anonymous tunnels last 10 minutes.
 */
public final class ServeoRunner extends SshTunnelRunner {
  private static final String LABEL = "serveo";
  private static final String SSH_BINARY = "ssh";
  private static final String SERVEO_HOST = "serveo.net";
  private static final Duration LIFETIME = Duration.ofMinutes(10);
  private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(30);
  private static final TunnelCapabilities CAPABILITIES =
      new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP),
          AddressShape.PUBLIC_URL,
          Optional.of(LIFETIME),
          true,
          true,
          Set.of(TunnelAuth.SSH_KEY),
          RunnerRequirement.ssh(),
          "anonymous 10 min, browser warning page");

  public ServeoRunner() {
    this(SSH_BINARY, System::currentTimeMillis, DEFAULT_STARTUP_TIMEOUT, defaultKnownHostsFile());
  }

  public ServeoRunner(LongSupplier clock) {
    this(SSH_BINARY, clock, DEFAULT_STARTUP_TIMEOUT, defaultKnownHostsFile());
  }

  public ServeoRunner(Path knownHostsFile) {
    this(SSH_BINARY, System::currentTimeMillis, DEFAULT_STARTUP_TIMEOUT, knownHostsFile);
  }

  ServeoRunner(String sshBinary, LongSupplier clock, Duration startupTimeout) {
    this(sshBinary, clock, startupTimeout, defaultKnownHostsFile());
  }

  ServeoRunner(String sshBinary, LongSupplier clock, Duration startupTimeout, Path knownHostsFile) {
    super(
        LABEL, sshBinary, clock, startupTimeout, ServeoOutputParser::findEndpoint, knownHostsFile);
  }

  @Override
  public TunnelProvider id() {
    return TunnelProvider.SERVEO;
  }

  @Override
  public TunnelCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  List<String> sshArguments(int localPort) {
    // Serveo's anonymous login uses zero-prompt keyboard-interactive, which BatchMode=yes disables.
    return List.of("-p", "443", "-T", "-R80:localhost:" + localPort, SERVEO_HOST);
  }

  @Override
  Optional<Duration> lifetime() {
    return Optional.of(LIFETIME);
  }
}
