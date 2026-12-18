package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.BearerToken;
import dev.mbanucu.phonerouter.core.auth.EndpointAuthorizer;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.AddressPrivacy;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** JSON resolution lookup for programs under /_resolve/<service>. */
public final class ResolutionRoutes implements HttpServer.Handler {
  public static final String BASE_PATH = "/_resolve/";
  private static final String JSON_TYPE = "application/json; charset=utf-8";
  private static final String NOT_FOUND = "Not Found";

  private final SqliteEndpointDao endpoints;
  private final EndpointAuthorizer authorizer;
  private final SqliteAuditDao auditLog;
  private final LongSupplier clock;
  private final Function<String, ShortcutMode> shortcutModes;

  public ResolutionRoutes(
      SqliteEndpointDao endpoints, TokenVerifier verifier, SqliteAuditDao auditLog) {
    this(
        endpoints,
        service -> ShortcutMode.AUTO,
        bearerAuthorizer(Objects.requireNonNull(verifier, "verifier")),
        auditLog,
        System::currentTimeMillis);
  }

  public ResolutionRoutes(
      SqliteEndpointDao endpoints,
      TokenVerifier verifier,
      SqliteAuditDao auditLog,
      LongSupplier clock) {
    this(
        endpoints,
        service -> ShortcutMode.AUTO,
        bearerAuthorizer(Objects.requireNonNull(verifier, "verifier")),
        auditLog,
        clock);
  }

  public ResolutionRoutes(
      SqliteEndpointDao endpoints, EndpointAuthorizer authorizer, SqliteAuditDao auditLog) {
    this(endpoints, service -> ShortcutMode.AUTO, authorizer, auditLog, System::currentTimeMillis);
  }

  public ResolutionRoutes(
      SqliteEndpointDao endpoints,
      EndpointAuthorizer authorizer,
      SqliteAuditDao auditLog,
      LongSupplier clock) {
    this(endpoints, service -> ShortcutMode.AUTO, authorizer, auditLog, clock);
  }

  public ResolutionRoutes(
      SqliteEndpointDao endpoints,
      EndpointAuthorizer authorizer,
      SqliteRouteDao routes,
      SqliteAuditDao auditLog) {
    this(endpoints, authorizer, routes, auditLog, System::currentTimeMillis);
  }

  public ResolutionRoutes(
      SqliteEndpointDao endpoints,
      EndpointAuthorizer authorizer,
      SqliteRouteDao routes,
      SqliteAuditDao auditLog,
      LongSupplier clock) {
    this(endpoints, modeLookup(routes), authorizer, auditLog, clock);
  }

  private ResolutionRoutes(
      SqliteEndpointDao endpoints,
      Function<String, ShortcutMode> shortcutModes,
      EndpointAuthorizer authorizer,
      SqliteAuditDao auditLog,
      LongSupplier clock) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.authorizer = Objects.requireNonNull(authorizer, "authorizer");
    this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.shortcutModes = Objects.requireNonNull(shortcutModes, "shortcutModes");
  }

  private static Function<String, ShortcutMode> modeLookup(SqliteRouteDao routes) {
    Objects.requireNonNull(routes, "routes");
    return service -> routes.findByName(service).map(Route::shortcutMode).orElse(ShortcutMode.AUTO);
  }

  private static EndpointAuthorizer bearerAuthorizer(TokenVerifier verifier) {
    return (request, endpoint) -> BearerToken.from(request).map(verifier::verify).orElse(false);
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
      return Response.methodNotAllowed("GET");
    }
    Optional<Endpoint> found = endpoints.findByService(service);
    long now = clock.getAsLong();
    if (found.isEmpty() || ResolutionExpiry.isExpired(found.get(), now)) {
      return Response.text(404, NOT_FOUND);
    }
    Endpoint endpoint = found.get();
    ShortcutMode mode = shortcutModes.apply(service);
    boolean fullView = authorizer.maySeeLocal(request, endpoint);
    if (mode == ShortcutMode.LOCAL_ONLY && !fullView) {
      return Response.text(404, NOT_FOUND);
    }
    if (!fullView && AddressPrivacy.isLocalAddress(endpoint.endpoint())) {
      return Response.text(404, NOT_FOUND);
    }
    recordResolve(request, endpoint);
    return json(200, lookupJson(endpoint, mode, fullView, now));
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

  private static String lookupJson(
      Endpoint endpoint, ShortcutMode mode, boolean fullView, long now) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", endpoint.service());
    fields.put("provider", endpoint.provider().wireValue());
    if (mode.allowsTunnel()) {
      fields.put("endpoint", endpoint.endpoint());
    }
    fields.put("generation", endpoint.generation());
    fields.put("issuedAt", endpoint.issuedAt());
    fields.put("expiresAt", endpoint.expiresAt());
    fields.put("health", endpoint.health().wireValue());
    Optional<String> fallback = visibleFallback(endpoint, mode, fullView);
    fallback.ifPresent(value -> fields.put("fallback", value));
    fields.put(
        "candidates",
        visibleCandidates(endpoint.candidates(), mode, fullView, now).stream()
            .map(Candidate::toFields)
            .toList());
    return Json.stringify(fields);
  }

  private static Optional<String> visibleFallback(
      Endpoint endpoint, ShortcutMode mode, boolean fullView) {
    if (!mode.allowsTunnel()) {
      return Optional.empty();
    }
    if (fullView && mode.allowsLocalExposure()) {
      return endpoint.fallback();
    }
    return AddressPrivacy.withoutLocalFallback(endpoint.fallback());
  }

  private static List<Candidate> visibleCandidates(
      List<Candidate> candidates, ShortcutMode mode, boolean fullView, long now) {
    List<Candidate> fresh =
        candidates.stream().filter(candidate -> candidate.expiresAt() > now).toList();
    if (!mode.allowsLocalExposure()) {
      return AddressPrivacy.withoutLocalCandidates(fresh);
    }
    if (mode == ShortcutMode.LOCAL_ONLY) {
      return fresh.stream().filter(candidate -> candidate.kind().isLocal()).toList();
    }
    return fullView ? fresh : AddressPrivacy.withoutLocalCandidates(fresh);
  }

  private static Response json(int status, String body) {
    return Response.text(status, JSON_TYPE, body);
  }
}
