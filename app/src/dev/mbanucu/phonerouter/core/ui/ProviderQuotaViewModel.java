package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** Android-free view model rendering provider usage and honest unknown quota limits. */
public final class ProviderQuotaViewModel {
  private static final String EMPTY_TEXT = "No tunnel providers";

  private ProviderQuotaSnapshot snapshot = ProviderQuotaSnapshot.empty();

  public void replace(ProviderQuotaSnapshot updated) {
    snapshot = Objects.requireNonNull(updated, "updated");
  }

  public String view() {
    if (snapshot.entries().isEmpty()) {
      return EMPTY_TEXT;
    }
    StringBuilder text = new StringBuilder();
    for (ProviderQuotaEntry entry : snapshot.entries()) {
      if (text.length() > 0) {
        text.append("\n\n");
      }
      appendEntry(text, entry);
    }
    return text.toString();
  }

  private static void appendEntry(StringBuilder text, ProviderQuotaEntry entry) {
    Optional<TunnelCapabilities> capabilities = entry.capabilities();
    text.append(entry.provider())
        .append("\nactive: ")
        .append(entry.activeServices())
        .append("\nlifetime: ")
        .append(
            capabilities
                .flatMap(TunnelCapabilities::lifetime)
                .map(ProviderQuotaViewModel::formatLifetime)
                .orElse("unknown"))
        .append("\nquota: unknown");
    capabilities.ifPresent(value -> text.append(" (").append(value.quotaNotes()).append(")"));
  }

  private static String formatLifetime(Duration lifetime) {
    long seconds = lifetime.getSeconds();
    if (seconds % 3_600L == 0) {
      return seconds / 3_600L + "h";
    }
    if (seconds % 60L == 0) {
      return seconds / 60L + "m";
    }
    return seconds + "s";
  }
}
