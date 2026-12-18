package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.admin.AdminGadgets;
import dev.mbanucu.phonerouter.core.admin.AdminRoutes;
import dev.mbanucu.phonerouter.core.admin.RegistryTransfer;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Routes directory requests: health, admin routes API, registry transfer, and 404 for the rest. */
public final class RouterHandler implements HttpServer.Handler {
  private static final String HEALTH_PATH = "/_health";
  private static final String ADMIN_PATH = "/_admin";
  private static final String HEALTH_JSON = "{\"ok\":true,\"version\":\"" + AppInfo.VERSION + "\"}";
  private static final int DEFAULT_BURST = 10;
  private static final double DEFAULT_REFILL_PER_SECOND = 1.0;

  private final AdminRoutes adminRoutes;
  private final AdminGadgets adminGadgets;
  private final RegistryTransfer registryTransfer;
  private final TokenBucketRateLimiter rateLimiter;

  public RouterHandler(SqlDatabase database) {
    this(
        database,
        new TokenBucketRateLimiter(DEFAULT_BURST, DEFAULT_REFILL_PER_SECOND, System::nanoTime));
  }

  public RouterHandler(SqlDatabase database, TokenBucketRateLimiter rateLimiter) {
    SqlDatabase required = Objects.requireNonNull(database, "database");
    this.adminRoutes = new AdminRoutes(new SqliteRouteDao(required));
    this.adminGadgets = new AdminGadgets(required);
    this.registryTransfer = new RegistryTransfer(required);
    this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter");
  }

  @Override
  public Response handle(Request request) throws Exception {
    if ("GET".equals(request.method()) && HEALTH_PATH.equals(request.target())) {
      return Response.text(200, "application/json; charset=utf-8", HEALTH_JSON);
    }
    if (isDirectoryOrRedirect(request.target())) {
      TokenBucketRateLimiter.Decision decision = rateLimiter.acquire(request.remoteAddress());
      if (!decision.allowed()) {
        return tooManyRequests(decision.retryAfterSeconds());
      }
    }
    if (RegistryTransfer.EXPORT_PATH.equals(request.path())
        || RegistryTransfer.IMPORT_PATH.equals(request.path())) {
      return registryTransfer.handle(request);
    }
    if (AdminGadgets.matchesPath(request.path())) {
      return adminGadgets.handle(request);
    }
    return adminRoutes.handle(request);
  }

  private static boolean isDirectoryOrRedirect(String target) {
    String path = pathOf(target);
    return !HEALTH_PATH.equals(path)
        && !ADMIN_PATH.equals(path)
        && !path.startsWith(ADMIN_PATH + "/");
  }

  private static Response tooManyRequests(long retryAfterSeconds) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Retry-After", Long.toString(retryAfterSeconds));
    return new Response(429, headers, "Too Many Requests".getBytes(StandardCharsets.UTF_8));
  }

  private static String pathOf(String target) {
    int queryStart = target.indexOf('?');
    return queryStart < 0 ? target : target.substring(0, queryStart);
  }
}
