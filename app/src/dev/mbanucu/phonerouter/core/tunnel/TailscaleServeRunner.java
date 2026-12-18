package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Runs {@code tailscale serve} as a tailnet-only tunnel provider plugin. */
public final class TailscaleServeRunner extends ProcessTunnelRunner {
  private static final String BINARY = "tailscale";
  private static final String INSTALL_HINT =
      "Install Tailscale and log in on this device (Termux userspace/proot is supported);"
          + " see https://tailscale.com/kb/1241/tailscale-up";
  private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofSeconds(30);
  private static final TunnelCapabilities CAPABILITIES =
      new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP, TunnelProtocol.TCP),
          AddressShape.PUBLIC_URL,
          Optional.empty(),
          false,
          false,
          Set.of(TunnelAuth.ACCOUNT_TOKEN),
          RunnerRequirement.binary(BINARY),
          "tailnet-only (Tailscale serve), no public internet, stable ts.net name");

  private final TunnelProtocol protocol;
  private final String socketPath;

  public static TailscaleServeRunner http() {
    return new TailscaleServeRunner(TunnelProtocol.HTTP, BINARY, "", DEFAULT_STARTUP_TIMEOUT);
  }

  public static TailscaleServeRunner tcp() {
    return new TailscaleServeRunner(TunnelProtocol.TCP, BINARY, "", DEFAULT_STARTUP_TIMEOUT);
  }

  public TailscaleServeRunner(
      TunnelProtocol protocol, String binary, String socketPath, Duration startupTimeout) {
    super(
        "tailscale serve",
        binary,
        INSTALL_HINT,
        "ts.net",
        startupTimeout,
        new TailscaleServeEndpointParser(requireHttpOrTcp(protocol)));
    this.protocol = protocol;
    this.socketPath = socketPath == null ? "" : socketPath.strip();
  }

  @Override
  public TunnelProvider id() {
    return TunnelProvider.TAILSCALE_SERVE;
  }

  @Override
  public TunnelCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  List<String> command(int localPort) {
    List<String> command = new ArrayList<>();
    command.add(binary());
    if (!socketPath.isEmpty()) {
      command.add("--socket=" + socketPath);
    }
    command.add("serve");
    if (protocol == TunnelProtocol.TCP) {
      command.add("--tcp=" + localPort);
      command.add("tcp://localhost:" + localPort);
    } else {
      command.add("--http=" + localPort);
      command.add("http://127.0.0.1:" + localPort);
    }
    return List.copyOf(command);
  }

  private static TunnelProtocol requireHttpOrTcp(TunnelProtocol protocol) {
    if (protocol != TunnelProtocol.HTTP && protocol != TunnelProtocol.TCP) {
      throw new IllegalArgumentException("Tailscale serve supports only HTTP or TCP: " + protocol);
    }
    return protocol;
  }
}
