package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.admin.AdminRoutes;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import java.util.Objects;

/** Routes directory requests: health, admin routes API, and 404 for the rest. */
public final class RouterHandler implements HttpServer.Handler {
  private static final String HEALTH_PATH = "/_health";
  private static final String HEALTH_JSON = "{\"ok\":true,\"version\":\"" + AppInfo.VERSION + "\"}";

  private final AdminRoutes adminRoutes;

  public RouterHandler(SqliteRouteDao routes) {
    this.adminRoutes = new AdminRoutes(Objects.requireNonNull(routes, "routes"));
  }

  @Override
  public Response handle(Request request) throws Exception {
    if ("GET".equals(request.method()) && HEALTH_PATH.equals(request.target())) {
      return Response.text(200, "application/json; charset=utf-8", HEALTH_JSON);
    }
    return adminRoutes.handle(request);
  }
}
