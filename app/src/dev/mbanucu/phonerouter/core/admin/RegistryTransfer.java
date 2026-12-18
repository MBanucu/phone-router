package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.events.EndpointEvent;
import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Registry export and import endpoints under /_admin/export and /_admin/import. */
public final class RegistryTransfer implements HttpServer.Handler {
  public static final String EXPORT_PATH = "/_admin/export";
  public static final String IMPORT_PATH = "/_admin/import";

  private final SqlDatabase database;
  private final SqliteRouteDao routes;
  private final SqliteEndpointDao endpoints;
  private final SqliteAuditDao auditLog;
  private final SqliteEventLog eventLog;
  private final EndpointEventPublisher eventPublisher;

  public RegistryTransfer(SqlDatabase database) {
    this(database, event -> {});
  }

  public RegistryTransfer(SqlDatabase database, EndpointEventPublisher eventPublisher) {
    this.database = Objects.requireNonNull(database, "database");
    this.routes = new SqliteRouteDao(database);
    this.endpoints = new SqliteEndpointDao(database, eventPublisher);
    this.auditLog = new SqliteAuditDao(database);
    this.eventLog = new SqliteEventLog(database);
    this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher");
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
      return AdminResponses.methodNotAllowed("GET, POST");
    }
    return AdminResponses.json(200, exportJson());
  }

  private Response handleImport(String method, String body) {
    if (!"POST".equals(method)) {
      return AdminResponses.methodNotAllowed("GET, POST");
    }
    JsonObject document = JsonObject.parse(body);
    List<Route> incomingRoutes = routesFrom(document);
    List<Endpoint> incomingEndpoints = endpointsFrom(document);
    Optional<Response> conflict = publicPathConflict(incomingRoutes);
    if (conflict.isPresent()) {
      return conflict.get();
    }
    saveAll(incomingRoutes, incomingEndpoints);
    return AdminResponses.json(200, exportJson());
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
    List<EndpointEvent> events =
        database.transaction(() -> saveAllInTransaction(incomingRoutes, incomingEndpoints));
    events.forEach(eventPublisher::publish);
  }

  private List<EndpointEvent> saveAllInTransaction(
      List<Route> incomingRoutes, List<Endpoint> incomingEndpoints) {
    List<EndpointEvent> events = new ArrayList<>();
    long now = System.currentTimeMillis();
    for (Route route : incomingRoutes) {
      saveRoute(route);
      recordImport(route.name(), 0L, now);
    }
    for (Endpoint endpoint : incomingEndpoints) {
      endpoints.restore(endpoint);
      recordImport(endpoint.service(), endpoint.generation(), now);
      events.add(eventLog.recordEndpointChanged(endpoint, now));
    }
    return List.copyOf(events);
  }

  private void recordImport(String service, long generation, long occurredAt) {
    auditLog.record(
        new AuditEntry(
            occurredAt, AuditAction.IMPORT, service, "admin", generation, "registry import"));
  }

  private void saveRoute(Route route) {
    if (routes.findByName(route.name()).isPresent()) {
      routes.update(route);
    } else {
      routes.create(route);
    }
  }
}
