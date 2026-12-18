package dev.mbanucu.phonerouter.core.tunnel;

import java.nio.file.Path;
import java.util.Objects;

/** Production wiring of every built-in tunnel provider runner. */
public final class BuiltInTunnelProviders {
  private BuiltInTunnelProviders() {}

  /** Builds the production registry for the given app-private ssh known_hosts file. */
  public static TunnelProviderRegistry registry(Path knownHostsFile) {
    Objects.requireNonNull(knownHostsFile, "knownHostsFile");
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    registry.registerFactory(CloudflaredRunner::new);
    registry.registerFactory(() -> PinggyRunner.http(System::currentTimeMillis, knownHostsFile));
    registry.registerFactory(() -> PinggyRunner.tcp(System::currentTimeMillis, knownHostsFile));
    registry.registerFactory(() -> new LocalhostRunRunner(knownHostsFile));
    registry.registerFactory(() -> new ServeoRunner(knownHostsFile));
    registry.registerFactory(TailscaleServeRunner::http);
    registry.registerFactory(TailscaleServeRunner::tcp);
    registry.registerFactory(ZrokRunner::new);
    return registry;
  }
}
