package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Read-only admin API for the audit log under /_admin/audit. */
public final class AdminAudit implements HttpServer.Handler {
  public static final String PATH = "/_admin/audit";
  private static final String JSON_TYPE = "application/json; charset=utf-8";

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
      return methodNotAllowed();
    }
    List<String> entries = auditLog.findAll().stream().map(AuditEntry::toJson).toList();
    return Response.text(200, JSON_TYPE, "[" + String.join(",", entries) + "]");
  }

  private static Response methodNotAllowed() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Allow", "GET");
    return new Response(405, headers, "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
  }
}
