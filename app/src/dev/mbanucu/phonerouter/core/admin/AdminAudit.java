package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.util.List;
import java.util.Objects;

/** Read-only admin API for the audit log under /_admin/audit. */
public final class AdminAudit implements HttpServer.Handler {
  public static final String PATH = "/_admin/audit";

  private final SqliteAuditDao auditLog;

  public AdminAudit(SqliteAuditDao auditLog) {
    this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
  }

  @Override
  public Response handle(Request request) {
    if (!PATH.equals(request.path())) {
      return Response.text(404, "Not Found");
    }
    if (!"GET".equals(request.method())) {
      return AdminResponses.methodNotAllowed("GET");
    }
    List<String> entries = auditLog.findAll().stream().map(AuditEntry::toJson).toList();
    return AdminResponses.json(200, "[" + String.join(",", entries) + "]");
  }
}
