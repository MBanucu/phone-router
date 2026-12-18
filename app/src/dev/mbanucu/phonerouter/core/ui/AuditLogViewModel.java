package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Android-free paginated audit log viewer with a redacted full-log export. */
public final class AuditLogViewModel {
  public static final String EXPORT_FILE_NAME = "phone-router-audit-export.jsonl";
  private static final int DEFAULT_PAGE_SIZE = 50;
  private static final String EMPTY_TEXT = "No audit entries yet";

  private final SqliteAuditDao auditLog;
  private final int pageSize;
  private int offset;
  private List<AuditEntry> entries = List.of();
  private boolean hasNext;

  public AuditLogViewModel(SqliteAuditDao auditLog) {
    this(auditLog, DEFAULT_PAGE_SIZE);
  }

  public AuditLogViewModel(SqliteAuditDao auditLog, int pageSize) {
    if (pageSize < 1) {
      throw new IllegalArgumentException("pageSize must be at least 1: " + pageSize);
    }
    this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
    this.pageSize = pageSize;
    load();
  }

  public List<AuditEntry> entries() {
    return entries;
  }

  public int pageSize() {
    return pageSize;
  }

  public int offset() {
    return offset;
  }

  public int pageNumber() {
    return offset / pageSize + 1;
  }

  public boolean hasPrevious() {
    return offset > 0;
  }

  public boolean hasNext() {
    return hasNext;
  }

  public void refresh() {
    load();
  }

  public boolean nextPage() {
    if (!hasNext) {
      return false;
    }
    offset += pageSize;
    load();
    return true;
  }

  public boolean previousPage() {
    if (offset == 0) {
      return false;
    }
    offset = Math.max(0, offset - pageSize);
    load();
    return true;
  }

  public String view() {
    if (entries.isEmpty()) {
      return EMPTY_TEXT;
    }
    StringBuilder text = new StringBuilder();
    for (AuditEntry entry : entries) {
      if (text.length() > 0) {
        text.append("\n\n");
      }
      appendEntry(text, entry);
    }
    return text.toString();
  }

  public String exportText() {
    return AuditExport.format(auditLog.findAll());
  }

  private void load() {
    List<AuditEntry> fetched = auditLog.findPage(pageSize + 1, offset);
    hasNext = fetched.size() > pageSize;
    entries = List.copyOf(fetched.subList(0, Math.min(fetched.size(), pageSize)));
  }

  private static void appendEntry(StringBuilder text, AuditEntry entry) {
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
}
