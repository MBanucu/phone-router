package dev.mbanucu.phonerouter.core.tunnel;

import java.time.Duration;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Renders a markdown capability table from registered provider descriptors. */
public final class CapabilityTable {
  private static final String HEADER =
      "| Provider | Protocols | Address | Lifetime | Expiry known | Interstitial | Auth | Runner"
          + " | Quota notes |";
  private static final String DIVIDER = "| --- | --- | --- | --- | --- | --- | --- | --- | --- |";

  private CapabilityTable() {}

  public static String render(Collection<TunnelProviderPlugin> plugins) {
    if (plugins == null) {
      throw new IllegalArgumentException("plugins must not be null");
    }
    StringBuilder table = new StringBuilder(HEADER).append('\n').append(DIVIDER);
    List<TunnelProviderPlugin> ordered =
        plugins.stream().sorted(Comparator.comparing(plugin -> plugin.id().wireValue())).toList();
    for (TunnelProviderPlugin plugin : ordered) {
      table.append('\n').append(row(plugin));
    }
    return table.toString();
  }

  private static String row(TunnelProviderPlugin plugin) {
    TunnelCapabilities capabilities = plugin.capabilities();
    return "| "
        + plugin.id().wireValue()
        + " | "
        + join(capabilities.protocols().stream().map(TunnelProtocol::wireValue).sorted().toList())
        + " | "
        + capabilities.addressShape().wireValue()
        + " | "
        + lifetime(capabilities)
        + " | "
        + yesNo(capabilities.expiryKnown())
        + " | "
        + yesNo(capabilities.interstitial())
        + " | "
        + join(capabilities.authModes().stream().map(TunnelAuth::wireValue).sorted().toList())
        + " | "
        + capabilities.runner().describe()
        + " | "
        + escapeCell(capabilities.quotaNotes())
        + " |";
  }

  private static String lifetime(TunnelCapabilities capabilities) {
    Optional<Duration> lifetime = capabilities.lifetime();
    return lifetime.isPresent() ? lifetime.get().toString() : "none";
  }

  private static String join(List<String> values) {
    return String.join(", ", values);
  }

  private static String yesNo(boolean value) {
    return value ? "yes" : "no";
  }

  private static String escapeCell(String value) {
    return value.replace("|", "\\|").replace('\n', ' ');
  }
}
