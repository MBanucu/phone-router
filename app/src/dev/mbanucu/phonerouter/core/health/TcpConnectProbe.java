package dev.mbanucu.phonerouter.core.health;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;

/** Health probe: a TCP connection to the host and port succeeds. */
public final class TcpConnectProbe implements HealthProbe {
  private final HealthProbeCapabilities capabilities;

  public TcpConnectProbe() {
    this(DEFAULT_TIMEOUT);
  }

  public TcpConnectProbe(Duration timeout) {
    capabilities =
        new HealthProbeCapabilities(ProbeTargetType.HOST_PORT, timeout, "TCP connect succeeds");
  }

  @Override
  public HealthProbeKind kind() {
    return HealthProbeKind.TCP;
  }

  @Override
  public HealthProbeCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public ProbeResult probe(HealthTarget target) {
    HostPortTarget hostTarget = HealthProbe.requireTarget(target, HostPortTarget.class);
    try (Socket socket = new Socket()) {
      socket.connect(
          new InetSocketAddress(hostTarget.host(), hostTarget.port()),
          HealthProbe.timeoutMillis(capabilities.timeout()));
      return ProbeResult.pass("connected");
    } catch (IOException error) {
      return ProbeResult.fail("connect failed: " + HealthProbe.errorDetail(error));
    }
  }
}
