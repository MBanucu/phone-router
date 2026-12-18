package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Runs the local cloudflared binary as a Cloudflare Quick tunnel provider plugin. */
public final class CloudflaredRunner extends ProcessTunnelRunner {
  private static final String BINARY = "cloudflared";
  private static final String INSTALL_HINT =
      "Install cloudflared and retry (Termux: pkg install cloudflared; other systems: "
          + "https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/)";
  private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(30);

  public CloudflaredRunner() {
    this(BINARY, DEFAULT_STARTUP_TIMEOUT);
  }

  public CloudflaredRunner(String binary, Duration startupTimeout) {
    super(
        "cloudflared",
        binary,
        INSTALL_HINT,
        "trycloudflare.com",
        startupTimeout,
        new TryCloudflareEndpointParser());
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
  List<String> command(int localPort) {
    return List.of(binary(), "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:" + localPort);
  }
}
