package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Formats audit entries as redacted JSON lines safe to share outside the admin screen. */
public final class AuditExport {
  private AuditExport() {}

  public static String format(List<AuditEntry> entries) {
    Objects.requireNonNull(entries, "entries");
    List<String> lines = new ArrayList<>();
    for (AuditEntry entry : entries) {
      lines.add(redact(Objects.requireNonNull(entry, "entry")).toJson());
    }
    return String.join("\n", lines);
  }

  private static AuditEntry redact(AuditEntry entry) {
    return new AuditEntry(
        entry.occurredAt(),
        entry.action(),
        ExportRedactor.redact(entry.service()),
        ExportRedactor.redact(entry.actor()),
        entry.generation(),
        ExportRedactor.redact(entry.reason()));
  }
}
