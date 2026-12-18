package dev.mbanucu.phonerouter.core.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Immutable, name-sorted snapshot of directory services and endpoints. */
public record ServiceListSnapshot(List<ServiceListEntry> entries) {
  public ServiceListSnapshot {
    Objects.requireNonNull(entries, "entries");
    List<ServiceListEntry> sorted = new ArrayList<>(entries);
    sorted.sort(Comparator.comparing(ServiceListEntry::name));
    entries = List.copyOf(sorted);
  }

  public static ServiceListSnapshot empty() {
    return new ServiceListSnapshot(List.of());
  }
}
