package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Filters and renders audit entries related to one provider or its routes. */
public final class ProviderAuditEntries {
  private static final String EMPTY_TEXT = "No audit entries for this provider";

  private ProviderAuditEntries() {}

  public static List<AuditEntry> filter(
      List<AuditEntry> entries, String provider, List<String> relatedServices) {
    List<AuditEntry> requiredEntries = List.copyOf(Objects.requireNonNull(entries, "entries"));
    String requiredProvider = Objects.requireNonNull(provider, "provider").strip();
    if (requiredProvider.isEmpty()) {
      throw new IllegalArgumentException("provider must not be blank");
    }
    List<String> services = List.copyOf(Objects.requireNonNull(relatedServices, "relatedServices"));
    Set<String> servicesSet = new HashSet<>(services);
    String needle = requiredProvider.toLowerCase(Locale.ROOT);
    List<AuditEntry> filtered = new ArrayList<>();
    for (AuditEntry entry : requiredEntries) {
      if (servicesSet.contains(entry.service())
          || entry.reason().toLowerCase(Locale.ROOT).contains(needle)) {
        filtered.add(entry);
      }
    }
    return List.copyOf(filtered);
  }

  public static String render(List<AuditEntry> entries) {
    List<AuditEntry> required = List.copyOf(Objects.requireNonNull(entries, "entries"));
    if (required.isEmpty()) {
      return EMPTY_TEXT;
    }
    StringBuilder text = new StringBuilder();
    for (int index = required.size() - 1; index >= 0; index--) {
      AuditEntry entry = required.get(index);
      if (text.length() > 0) {
        text.append("\n\n");
      }
      text.append("time: ")
          .append(Instant.ofEpochMilli(entry.occurredAt()))
          .append("\naction: ")
          .append(entry.action().wireValue())
          .append("\nservice: ")
          .append(entry.service())
          .append("\nactor: ")
          .append(entry.actor())
          .append("\ngeneration: ")
          .append(entry.generation());
      if (!entry.reason().isEmpty()) {
        text.append("\nreason: ").append(entry.reason());
      }
    }
    return text.toString();
  }
}
