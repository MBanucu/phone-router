package dev.mbanucu.phonerouter.core.tunnel;

import java.nio.file.Path;
import java.util.Objects;

/** Production wiring of every built-in tunnel provider runner. */
public final class BuiltInTunnelProviders {
  private BuiltInTunnelProviders() {}

  /** Builds the production registry for the given app-private ssh known_hosts file. */
  public static TunnelProviderRegistry registry(Path knownHostsFile) {
    Objects.requireNonNull(knownHostsFile, "knownHostsFile");
    return new TunnelProviderRegistry();
  }
}
