package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Filters and renders audit entries belonging to one gadget and its services. */
public final class GadgetAuditEntries {
  private static final String EMPTY_TEXT = "No audit entries for this gadget";

  private GadgetAuditEntries() {}

  public static List<AuditEntry> filter(
      List<AuditEntry> entries, String gadgetName, List<String> ownedServices) {
    List<AuditEntry> requiredEntries = List.copyOf(Objects.requireNonNull(entries, "entries"));
    if (gadgetName == null || gadgetName.isBlank()) {
      throw new IllegalArgumentException("gadgetName must not be blank");
    }
    List<String> services = List.copyOf(Objects.requireNonNull(ownedServices, "ownedServices"));
    Set<String> targets = new HashSet<>(services);
    targets.add(gadgetName.strip());
    List<AuditEntry> filtered = new ArrayList<>();
    for (AuditEntry entry : requiredEntries) {
      if (targets.contains(entry.service())) {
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
