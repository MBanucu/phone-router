package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Runs {@code zrok2 share public} as a zrok tunnel provider plugin. */
public final class ZrokRunner extends ProcessTunnelRunner {
  private static final String BINARY = "zrok2";
  private static final String INSTALL_HINT =
      "Install zrok2 and enable an environment first (https://docs.zrok.io/docs/guides/install/),"
          + " then run: zrok2 enable <token>";
  private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(30);
  private static final TunnelCapabilities CAPABILITIES =
      new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP),
          AddressShape.PUBLIC_URL,
          Optional.empty(),
          false,
          true,
          Set.of(TunnelAuth.ACCOUNT_TOKEN),
          RunnerRequirement.binary(BINARY),
          "account required, free 5 GB/day, share URL per run, unverified interstitial");

  public ZrokRunner() {
    this(BINARY, DEFAULT_STARTUP_TIMEOUT);
  }

  public ZrokRunner(String binary, Duration startupTimeout) {
    super("zrok", binary, INSTALL_HINT, "zrok", startupTimeout, new ZrokEndpointParser());
  }

  @Override
  public TunnelProvider id() {
    return TunnelProvider.ZROK;
  }

  @Override
  public TunnelCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  List<String> command(int localPort) {
    return List.of(binary(), "share", "public", "--headless", "http://127.0.0.1:" + localPort);
  }
}
