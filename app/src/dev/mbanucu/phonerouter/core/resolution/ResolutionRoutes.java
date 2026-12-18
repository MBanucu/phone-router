package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.BearerToken;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** JSON resolution lookup for programs under /_resolve/<service>. */
public final class ResolutionRoutes implements HttpServer.Handler {
  public static final String BASE_PATH = "/_resolve/";
  private static final String JSON_TYPE = "application/json; charset=utf-8";
  private static final String NOT_FOUND = "Not Found";

  private final SqliteEndpointDao endpoints;
  private final TokenVerifier verifier;
  private final SqliteAuditDao auditLog;

  public ResolutionRoutes(
      SqliteEndpointDao endpoints, TokenVerifier verifier, SqliteAuditDao auditLog) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.verifier = Objects.requireNonNull(verifier, "verifier");
    this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
  }

  public static boolean handles(String path) {
    return path.startsWith(BASE_PATH);
  }

  @Override
  public Response handle(Request request) {
    String service = serviceName(request.path());
    if (service.isEmpty()) {
      return Response.text(404, NOT_FOUND);
    }
    if (!"GET".equals(request.method())) {
      return methodNotAllowed();
    }
    Optional<Endpoint> found = endpoints.findByService(service);
    if (found.isEmpty()) {
      return Response.text(404, NOT_FOUND);
    }
    Endpoint endpoint = found.get();
    recordResolve(request, endpoint);
    return json(200, lookupJson(endpoint, isAuthorized(request)));
  }

  private void recordResolve(Request request, Endpoint endpoint) {
    auditLog.record(
        new AuditEntry(
            System.currentTimeMillis(),
            AuditAction.RESOLVE,
            endpoint.service(),
            request.remoteAddress(),
            endpoint.generation()));
  }

  private static String serviceName(String path) {
    if (!path.startsWith(BASE_PATH)) {
      return "";
    }
    String service = path.substring(BASE_PATH.length());
    return service.contains("/") ? "" : service;
  }

  private boolean isAuthorized(Request request) {
    return BearerToken.from(request).map(verifier::verify).orElse(false);
  }

  private static String lookupJson(Endpoint endpoint, boolean authorized) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", endpoint.service());
    fields.put("provider", endpoint.provider().wireValue());
    fields.put("endpoint", endpoint.endpoint());
    fields.put("generation", endpoint.generation());
    fields.put("issuedAt", endpoint.issuedAt());
    fields.put("expiresAt", endpoint.expiresAt());
    fields.put("health", endpoint.health().wireValue());
    endpoint.fallback().ifPresent(value -> fields.put("fallback", value));
    fields.put(
        "candidates",
        visibleCandidates(endpoint.candidates(), authorized).stream()
            .map(Candidate::toFields)
            .toList());
    return Json.stringify(fields);
  }

  private static List<Candidate> visibleCandidates(List<Candidate> candidates, boolean authorized) {
    if (authorized) {
      return candidates;
    }
    return candidates.stream().filter(candidate -> !candidate.kind().isLocal()).toList();
  }

  private static Response methodNotAllowed() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Allow", "GET");
    return new Response(405, headers, "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
  }

  private static Response json(int status, String body) {
    return Response.text(status, JSON_TYPE, body);
  }
}
