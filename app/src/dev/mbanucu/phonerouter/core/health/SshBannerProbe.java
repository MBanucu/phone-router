package dev.mbanucu.phonerouter.core.health;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Health probe: TCP connect succeeds and the first line is an SSH banner. */
public final class SshBannerProbe implements HealthProbe {
  private final HealthProbeCapabilities capabilities;

  public SshBannerProbe() {
    this(DEFAULT_TIMEOUT);
  }

  public SshBannerProbe(Duration timeout) {
    capabilities =
        new HealthProbeCapabilities(
            ProbeTargetType.HOST_PORT, timeout, "TCP connect and SSH banner line");
  }

  @Override
  public HealthProbeKind kind() {
    return HealthProbeKind.SSH_BANNER;
  }

  @Override
  public HealthProbeCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public ProbeResult probe(HealthTarget target) {
    HostPortTarget hostTarget = HealthProbe.requireTarget(target, HostPortTarget.class);
    try (Socket socket = new Socket()) {
      int timeoutMillis = HealthProbe.timeoutMillis(capabilities.timeout());
      socket.connect(new InetSocketAddress(hostTarget.host(), hostTarget.port()), timeoutMillis);
      socket.setSoTimeout(timeoutMillis);
      BufferedReader reader =
          new BufferedReader(
              new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
      String banner = reader.readLine();
      if (banner == null) {
        return ProbeResult.fail("connection closed before banner");
      }
      if (banner.startsWith("SSH-")) {
        return ProbeResult.pass("SSH banner: " + banner);
      }
      return ProbeResult.fail("unexpected banner: " + banner);
    } catch (IOException error) {
      return ProbeResult.fail("banner read failed: " + HealthProbe.errorDetail(error));
    }
  }
}
