package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.EndpointAuthorizer;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.AddressPrivacy;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Browser redirects from /<service> to the current tunnel endpoint. */
public final class RedirectRoutes implements HttpServer.Handler {
  private static final String NOT_FOUND = "Not Found";

  private final SqliteEndpointDao endpoints;
  private final SqliteRouteDao routes;
  private final SqliteAuditDao auditLog;
  private final EndpointAuthorizer authorizer;
  private final LongSupplier clock;

  public RedirectRoutes(
      SqliteEndpointDao endpoints, SqliteRouteDao routes, SqliteAuditDao auditLog) {
    this(endpoints, routes, auditLog, (request, endpoint) -> false, System::currentTimeMillis);
  }

  public RedirectRoutes(
      SqliteEndpointDao endpoints,
      SqliteRouteDao routes,
      SqliteAuditDao auditLog,
      LongSupplier clock) {
    this(endpoints, routes, auditLog, (request, endpoint) -> false, clock);
  }

  public RedirectRoutes(
      SqliteEndpointDao endpoints,
      SqliteRouteDao routes,
      SqliteAuditDao auditLog,
      EndpointAuthorizer authorizer) {
    this(endpoints, routes, auditLog, authorizer, System::currentTimeMillis);
  }

  public RedirectRoutes(
      SqliteEndpointDao endpoints,
      SqliteRouteDao routes,
      SqliteAuditDao auditLog,
      EndpointAuthorizer authorizer,
      LongSupplier clock) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.routes = Objects.requireNonNull(routes, "routes");
    this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
    this.authorizer = Objects.requireNonNull(authorizer, "authorizer");
    this.clock = Objects.requireNonNull(clock, "clock");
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
    String publicPath = "/" + service.get();
    if (!isRedirectRoute(routes.findByPublicPath(publicPath), publicPath)) {
      return Response.text(404, NOT_FOUND);
    }
    Optional<Endpoint> found = endpoints.findByService(service.get());
    if (found.isEmpty() || ResolutionExpiry.isExpired(found.get(), clock.getAsLong())) {
      return Response.text(404, NOT_FOUND);
    }
    Endpoint endpoint = found.get();
    if (AddressPrivacy.isLocalAddress(endpoint.endpoint())
        && !authorizer.maySeeLocal(request, endpoint)) {
      return Response.text(404, NOT_FOUND);
    }
    String pathTail = path.substring(1 + service.get().length());
    String location = location(endpoint.endpoint(), pathTail, request.target());
    if (!isSafeHttpLocation(location)) {
      return Response.text(404, NOT_FOUND);
    }
    recordRedirect(request, endpoint);
    return redirect(location);
  }

  private static boolean isRedirectRoute(Optional<Route> route, String publicPath) {
    if (route.isEmpty()) {
      return false;
    }
    Route candidate = route.get();
    return candidate.publicPath().equals(publicPath)
        && candidate.status() == RouteStatus.ACTIVE
        && candidate.resolution() == ResolutionMode.REDIRECT
        && candidate.shortcutMode() != ShortcutMode.LOCAL_ONLY;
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

  private static boolean isSafeHttpLocation(String location) {
    String lower = location.toLowerCase();
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
      return false;
    }
    for (int index = 0; index < location.length(); index++) {
      char character = location.charAt(index);
      if (character < 0x20 || character == 0x7f) {
        return false;
      }
    }
    return true;
  }

  private static Response redirect(String location) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Location", location);
    return new Response(302, headers, new byte[0]);
  }
}
