package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Registry export and import endpoints under /_admin/export and /_admin/import. */
public final class RegistryTransfer implements HttpServer.Handler {
  public static final String EXPORT_PATH = "/_admin/export";
  public static final String IMPORT_PATH = "/_admin/import";
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  private final SqlDatabase database;
  private final SqliteRouteDao routes;
  private final SqliteEndpointDao endpoints;

  public RegistryTransfer(SqlDatabase database) {
    this.database = Objects.requireNonNull(database, "database");
    this.routes = new SqliteRouteDao(database);
    this.endpoints = new SqliteEndpointDao(database);
  }

  @Override
  public Response handle(Request request) {
    try {
      if (EXPORT_PATH.equals(request.path())) {
        return handleExport(request.method());
      }
      if (IMPORT_PATH.equals(request.path())) {
        return handleImport(request.method(), request.bodyText());
      }
      return Response.text(404, "Not Found");
    } catch (IllegalArgumentException e) {
      return Response.text(400, e.getMessage());
    }
  }

  private Response handleExport(String method) {
    if (!"GET".equals(method)) {
      return methodNotAllowed();
    }
    return json(200, exportJson());
  }

  private Response handleImport(String method, String body) {
    if (!"POST".equals(method)) {
      return methodNotAllowed();
    }
    JsonObject document = JsonObject.parse(body);
    List<Route> incomingRoutes = routesFrom(document);
    List<Endpoint> incomingEndpoints = endpointsFrom(document);
    Optional<Response> conflict = publicPathConflict(incomingRoutes);
    if (conflict.isPresent()) {
      return conflict.get();
    }
    saveAll(incomingRoutes, incomingEndpoints);
    return json(200, exportJson());
  }

  private String exportJson() {
    List<String> routeItems = routes.findAll().stream().map(Route::toJson).toList();
    List<String> endpointItems = endpoints.findAll().stream().map(Endpoint::toJson).toList();
    return "{\"routes\":["
        + String.join(",", routeItems)
        + "],\"endpoints\":["
        + String.join(",", endpointItems)
        + "]}";
  }

  private static List<Route> routesFrom(JsonObject document) {
    List<Route> parsed = new ArrayList<>();
    for (JsonObject item : document.requireObjectList("routes")) {
      parsed.add(Route.fromObject(item));
    }
    return List.copyOf(parsed);
  }

  private static List<Endpoint> endpointsFrom(JsonObject document) {
    List<Endpoint> parsed = new ArrayList<>();
    for (JsonObject item : document.requireObjectList("endpoints")) {
      parsed.add(Endpoint.fromObject(item));
    }
    return List.copyOf(parsed);
  }

  private Optional<Response> publicPathConflict(List<Route> incomingRoutes) {
    for (Route route : incomingRoutes) {
      Optional<Route> owner = routes.findByPublicPath(route.publicPath());
      if (owner.isPresent() && !owner.get().name().equals(route.name())) {
        return Optional.of(Response.text(409, "publicPath already in use: " + route.publicPath()));
      }
    }
    return Optional.empty();
  }

  private void saveAll(List<Route> incomingRoutes, List<Endpoint> incomingEndpoints) {
    database.transaction(() -> {
      for (Route route : incomingRoutes) {
        saveRoute(route);
      }
      for (Endpoint endpoint : incomingEndpoints) {
        endpoints.restore(endpoint);
      }
      return null;
    });
  }

  private void saveRoute(Route route) {
    if (routes.findByName(route.name()).isPresent()) {
      routes.update(route);
    } else {
      routes.create(route);
    }
  }

  private static Response methodNotAllowed() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Allow", "GET, POST");
    return new Response(405, headers, "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
  }

  private static Response json(int status, String body) {
    return Response.text(status, JSON_TYPE, body);
  }
}
