package dev.mbanucu.phonerouter.core.auth;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** Renders a markdown capability table from registered auth provider descriptors. */
public final class AuthProviderCapabilityTable {
  private static final String HEADER = "| Provider | Available | Interactive | Description |";
  private static final String DIVIDER = "| --- | --- | --- | --- |";

  private AuthProviderCapabilityTable() {}

  public static String render(Collection<AuthProvider> providers) {
    if (providers == null) {
      throw new IllegalArgumentException("providers must not be null");
    }
    StringBuilder table = new StringBuilder(HEADER).append('\n').append(DIVIDER);
    List<AuthProvider> ordered =
        providers.stream()
            .sorted(Comparator.comparing(provider -> provider.kind().wireValue()))
            .toList();
    for (AuthProvider provider : ordered) {
      table.append('\n').append(row(provider));
    }
    return table.toString();
  }

  private static String row(AuthProvider provider) {
    AuthProviderCapabilities capabilities = provider.capabilities();
    return "| "
        + provider.kind().wireValue()
        + " | "
        + yesNo(capabilities.available())
        + " | "
        + yesNo(capabilities.interactive())
        + " | "
        + escape(capabilities.description())
        + " |";
  }

  private static String yesNo(boolean value) {
    return value ? "yes" : "no";
  }

  private static String escape(String value) {
    return value.replace("|", "\\|").replace('\n', ' ');
  }
}
