package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** HTTP CRUD API for routes under /_admin/routes. */
public final class AdminRoutes implements HttpServer.Handler {
  public static final String BASE_PATH = "/_admin/routes";
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  private final SqliteRouteDao routes;

  public AdminRoutes(SqliteRouteDao routes) {
    this.routes = Objects.requireNonNull(routes, "routes");
  }

  @Override
  public Response handle(Request request) {
    try {
      return route(request);
    } catch (IllegalArgumentException e) {
      return Response.text(400, e.getMessage());
    }
  }

  private Response route(Request request) {
    String path = pathOf(request.target());
    if (BASE_PATH.equals(path)) {
      return handleCollection(request);
    }
    if (!path.startsWith(BASE_PATH + "/")) {
      return Response.text(404, "Not Found");
    }
    String name = path.substring(BASE_PATH.length() + 1);
    if (name.isEmpty() || name.contains("/")) {
      return Response.text(404, "Not Found");
    }
    return handleItem(request.method(), name, request.bodyText());
  }

  private Response handleCollection(Request request) {
    switch (request.method()) {
      case "GET":
        return listRoutes();
      case "POST":
        return createRoute(request.bodyText());
      default:
        return methodNotAllowed();
    }
  }

  private Response handleItem(String method, String name, String body) {
    switch (method) {
      case "GET":
        return getRoute(name);
      case "PUT":
        return updateRoute(name, body);
      case "DELETE":
        return deleteRoute(name);
      default:
        return methodNotAllowed();
    }
  }

  private Response listRoutes() {
    List<String> items = routes.findAll().stream().map(Route::toJson).toList();
    return json(200, "[" + String.join(",", items) + "]");
  }

  private Response createRoute(String body) {
    Route route = Route.fromJson(body);
    Optional<Response> conflict = conflictFor(route);
    if (conflict.isPresent()) {
      return conflict.get();
    }
    routes.create(route);
    return json(201, route.toJson());
  }

  private Response getRoute(String name) {
    Optional<Route> route = routes.findByName(name);
    if (route.isEmpty()) {
      return Response.text(404, "Not Found");
    }
    return json(200, route.get().toJson());
  }

  private Response updateRoute(String name, String body) {
    Route route = Route.fromJson(body);
    if (!route.name().equals(name)) {
      throw new IllegalArgumentException("route name must match path: " + name);
    }
    Optional<Response> conflict = publicPathConflict(route);
    if (conflict.isPresent()) {
      return conflict.get();
    }
    if (!routes.update(route)) {
      return Response.text(404, "Not Found");
    }
    return json(200, route.toJson());
  }

  private Response deleteRoute(String name) {
    if (!routes.delete(name)) {
      return Response.text(404, "Not Found");
    }
    return new Response(204, Collections.emptyMap(), new byte[0]);
  }

  private Optional<Response> conflictFor(Route route) {
    if (routes.findByName(route.name()).isPresent()) {
      return Optional.of(Response.text(409, "route already exists: " + route.name()));
    }
    return publicPathConflict(route);
  }

  private Optional<Response> publicPathConflict(Route route) {
    Optional<Route> owner = routes.findByPublicPath(route.publicPath());
    if (owner.isPresent() && !owner.get().name().equals(route.name())) {
      return Optional.of(Response.text(409, "publicPath already in use: " + route.publicPath()));
    }
    return Optional.empty();
  }

  private static Response methodNotAllowed() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Allow", "GET, POST, PUT, DELETE");
    return new Response(405, headers, "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
  }

  private static Response json(int status, String body) {
    return Response.text(status, JSON_TYPE, body);
  }

  private static String pathOf(String target) {
    int queryStart = target.indexOf('?');
    return queryStart < 0 ? target : target.substring(0, queryStart);
  }
}
