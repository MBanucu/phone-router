package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Read-only admin API for the audit log under /_admin/audit. */
public final class AdminAudit implements HttpServer.Handler {
  public static final String PATH = "/_admin/audit";
  private static final int DEFAULT_LIMIT = 100;
  private static final int MAX_LIMIT = 1000;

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
    Page page;
    try {
      page = pageFrom(request.target());
    } catch (IllegalArgumentException error) {
      return Response.text(400, error.getMessage());
    }
    List<String> entries =
        auditLog.findPage(page.limit(), page.offset()).stream().map(AuditEntry::toJson).toList();
    return AdminResponses.json(200, "[" + String.join(",", entries) + "]");
  }

  private static Page pageFrom(String target) {
    int queryStart = target.indexOf('?');
    Map<String, String> parameters = new LinkedHashMap<>();
    if (queryStart >= 0 && queryStart + 1 < target.length()) {
      for (String pair : target.substring(queryStart + 1).split("&")) {
        if (pair.isEmpty()) {
          continue;
        }
        int equals = pair.indexOf('=');
        String name = equals < 0 ? pair : pair.substring(0, equals);
        String value = equals < 0 ? "" : pair.substring(equals + 1);
        parameters.put(name, value);
      }
    }
    int limit =
        parsePositive(parameters.getOrDefault("limit", Integer.toString(DEFAULT_LIMIT)), "limit");
    int offset = parseNonNegative(parameters.getOrDefault("offset", "0"), "offset");
    if (limit > MAX_LIMIT) {
      throw new IllegalArgumentException("limit must be at most " + MAX_LIMIT);
    }
    return new Page(limit, offset);
  }

  private static int parsePositive(String value, String fieldName) {
    int parsed = parseNonNegative(value, fieldName);
    if (parsed < 1) {
      throw new IllegalArgumentException(fieldName + " must be at least 1");
    }
    return parsed;
  }

  private static int parseNonNegative(String value, String fieldName) {
    try {
      int parsed = Integer.parseInt(value);
      if (parsed < 0) {
        throw new IllegalArgumentException(fieldName + " must not be negative");
      }
      return parsed;
    } catch (NumberFormatException error) {
      throw new IllegalArgumentException(fieldName + " must be an integer");
    }
  }

  private record Page(int limit, int offset) {}
}
