package dev.mbanucu.phonerouter.core.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Immutable, provider-sorted snapshot of active tunnel usage and capability quota notes. */
public record ProviderQuotaSnapshot(List<ProviderQuotaEntry> entries) {
  public ProviderQuotaSnapshot {
    Objects.requireNonNull(entries, "entries");
    List<ProviderQuotaEntry> sorted = new ArrayList<>();
    for (ProviderQuotaEntry entry : entries) {
      sorted.add(Objects.requireNonNull(entry, "entry"));
    }
    sorted.sort(Comparator.comparing(ProviderQuotaEntry::provider));
    entries = List.copyOf(sorted);
  }

  public static ProviderQuotaSnapshot empty() {
    return new ProviderQuotaSnapshot(List.of());
  }
}
