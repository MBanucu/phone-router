package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Browser redirects from /<service> to the current tunnel endpoint. */
public final class RedirectRoutes implements HttpServer.Handler {
  private static final String NOT_FOUND = "Not Found";

  private final SqliteEndpointDao endpoints;
  private final SqliteAuditDao auditLog;

  public RedirectRoutes(SqliteEndpointDao endpoints, SqliteAuditDao auditLog) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
  }

  /** True for a service path that is not an internal /_ name. */
  public static boolean handles(String path) {
    return serviceOf(path).isPresent();
  }

  /** The service name in the first path segment. */
  private static Optional<String> serviceOf(String path) {
    if (!path.startsWith("/") || path.startsWith("/_")) {
      return Optional.empty();
    }
    int slash = path.indexOf('/', 1);
    int end = slash < 0 ? path.length() : slash;
    return end > 1 ? Optional.of(path.substring(1, end)) : Optional.empty();
  }

  @Override
  public Response handle(Request request) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    String path = request.path();
    Optional<String> service = serviceOf(path);
    if (service.isEmpty()) {
      return Response.text(404, NOT_FOUND);
    }
    Optional<Endpoint> found = endpoints.findByService(service.get());
    if (found.isEmpty()) {
      return Response.text(404, NOT_FOUND);
    }
    Endpoint endpoint = found.get();
    String pathTail = path.substring(1 + service.get().length());
    recordRedirect(request, endpoint);
    return redirect(location(endpoint.endpoint(), pathTail, request.target()));
  }

  private void recordRedirect(Request request, Endpoint endpoint) {
    auditLog.record(
        new AuditEntry(
            System.currentTimeMillis(),
            AuditAction.REDIRECT,
            endpoint.service(),
            request.remoteAddress(),
            endpoint.generation()));
  }

  private static String location(String endpoint, String pathTail, String target) {
    int queryStart = target.indexOf('?');
    String query = queryStart < 0 ? "" : target.substring(queryStart);
    return endpoint + pathTail + query;
  }

  private static Response redirect(String location) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Location", location);
    return new Response(302, headers, new byte[0]);
  }
}
