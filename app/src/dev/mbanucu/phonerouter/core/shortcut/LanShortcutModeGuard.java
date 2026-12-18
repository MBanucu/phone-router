package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Hides routes whose shortcutMode disallows local exposure from the LAN directory listener while
 * leaving the loopback directory handler untouched.
 */
public final class LanShortcutModeGuard implements HttpServer.Handler {
  private static final String NOT_FOUND = "Not Found";
  private static final String ROUTES_PATH = "/_admin/routes";
  private static final String RESOLVE_PREFIX = "/_resolve/";

  private final HttpServer.Handler delegate;
  private final SqliteRouteDao routes;

  public LanShortcutModeGuard(HttpServer.Handler delegate, SqliteRouteDao routes) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.routes = Objects.requireNonNull(routes, "routes");
  }

  @Override
  public Response handle(Request request) throws Exception {
    if (hidesService(request.path())) {
      return Response.text(404, NOT_FOUND);
    }
    Response response = delegate.handle(request);
    if (isRouteListing(request, response)) {
      return filterRouteListing(response);
    }
    return response;
  }

  private boolean hidesService(String path) {
    return serviceOf(path)
        .flatMap(routes::findByName)
        .map(route -> !route.shortcutMode().allowsLocalExposure())
        .orElse(false);
  }

  private static Optional<String> serviceOf(String path) {
    if (path.startsWith(RESOLVE_PREFIX)) {
      String service = path.substring(RESOLVE_PREFIX.length());
      return service.isEmpty() || service.contains("/") ? Optional.empty() : Optional.of(service);
    }
    if (!path.startsWith("/") || path.startsWith("/_")) {
      return Optional.empty();
    }
    int slash = path.indexOf('/', 1);
    int end = slash < 0 ? path.length() : slash;
    return end > 1 ? Optional.of(path.substring(1, end)) : Optional.empty();
  }

  private static boolean isRouteListing(Request request, Response response) {
    return "GET".equals(request.method())
        && ROUTES_PATH.equals(request.path())
        && response.status() == 200;
  }

  private Response filterRouteListing(Response response) {
    Object parsed = Json.parse(new String(response.body(), StandardCharsets.UTF_8));
    if (!(parsed instanceof List<?> items)) {
      return response;
    }
    List<Object> visible = new ArrayList<>();
    for (Object item : items) {
      if (routeVisible(item)) {
        visible.add(item);
      }
    }
    byte[] body = Json.stringify(visible).getBytes(StandardCharsets.UTF_8);
    return new Response(response.status(), response.headers(), body);
  }

  private boolean routeVisible(Object item) {
    if (!(item instanceof Map<?, ?> fields) || !(fields.get("name") instanceof String name)) {
      return false;
    }
    Optional<Route> route = routes.findByName(name);
    return route.isEmpty() || route.get().shortcutMode().allowsLocalExposure();
  }
}
