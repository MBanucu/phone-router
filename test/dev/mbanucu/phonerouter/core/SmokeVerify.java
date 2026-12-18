package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.handover.Acknowledgement;
import dev.mbanucu.phonerouter.core.handover.HandoverReason;
import dev.mbanucu.phonerouter.core.handover.HandoverRequest;
import dev.mbanucu.phonerouter.core.handover.HandoverRetirement;
import dev.mbanucu.phonerouter.core.handover.HandoverStarted;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Fixture directory for scripts/verify-smoke.sh: real routing, agent, event and handover wiring
 * with a redirect route plus loopback-only rotate/state verification endpoints.
 */
public final class SmokeVerify {
  private static final String TOKEN = "verify-smoke-token";
  private static final String GADGET = "laptop-agent";
  private static final String SERVICE = "dummy";
  private static final String ROTATE_PATH = "/_verify/rotate";
  private static final String STATE_PATH = "/_verify/state";
  private static final String JSON_TYPE = "application/json; charset=utf-8";
  private static final long SWEEP_INTERVAL_MILLIS = 20L;
  private static final long ACK_DEADLINE_LIMIT_MILLIS = 60_000L;
  private static final long ENDPOINT_LIFETIME_MILLIS = 10 * 60_000L;
  private static final long LEASE_LIFETIME_MILLIS = 15 * 60_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-smoke-verify");
    SqlDatabase database =
        new SerializedSqlDatabase(new SqliteCliDatabase(directory.resolve("verify.db")));
    initialize(database);
    EventHub hub = new EventHub();
    TokenVerifier verifier = TOKEN::equals;
    RouterHandler router =
        new RouterHandler(
            database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier, hub);
    List<HandoverRetirement> retirements = new CopyOnWriteArrayList<>();
    router.handovers().addRetirementListener(retirements::add);
    startSweeper(router);
    TokenAuth secured = new TokenAuth(router, verifier);
    HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(),
            0,
            request -> route(request, secured, router, retirements, hub));
    Runtime.getRuntime().addShutdownHook(new Thread(() -> close(server, directory)));
    server.start();
    System.out.println("READY " + server.port() + " " + TOKEN);
    System.out.flush();
    Thread.currentThread().join();
  }

  private static void initialize(SqlDatabase database) {
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    new SqliteRouteDao(database).create(route());
  }

  private static Route route() {
    return new Route(
        SERVICE,
        Provider.TERMUX,
        Protocol.WEBSITE,
        "/" + SERVICE,
        "http://127.0.0.1:9",
        AuthMode.PUBLIC,
        RouteStatus.ACTIVE,
        TunnelProvider.CLOUDFLARE_QUICK,
        ResolutionMode.REDIRECT,
        TunnelOwner.SUPERVISED,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "loopback smoke dummy");
  }

  private static void startSweeper(RouterHandler router) {
    Thread sweeper =
        new Thread(
            () -> {
              while (true) {
                router.handovers().sweep(System.currentTimeMillis());
                try {
                  Thread.sleep(SWEEP_INTERVAL_MILLIS);
                } catch (InterruptedException e) {
                  return;
                }
              }
            },
            "smoke-handover-sweeper");
    sweeper.setDaemon(true);
    sweeper.start();
  }

  private static Response route(
      Request request,
      HttpServer.Handler secured,
      RouterHandler router,
      List<HandoverRetirement> retirements,
      EventHub hub)
      throws Exception {
    if (ROTATE_PATH.equals(request.path())) {
      return handleRotate(request, router);
    }
    if (STATE_PATH.equals(request.path())) {
      return handleState(request, router, retirements, hub);
    }
    return secured.handle(request);
  }

  private static Response handleRotate(Request request, RouterHandler router) {
    if (!"POST".equals(request.method())) {
      return Response.methodNotAllowed("POST");
    }
    try {
      JsonObject body = JsonObject.parse(request.bodyText());
      String address = body.requireString("endpoint");
      long ackDeadlineMs = body.requireLong("ackDeadlineMs");
      long drainGraceMs = body.requireLong("drainGraceMs");
      requireBounded(ackDeadlineMs, 1L, "ackDeadlineMs");
      requireBounded(drainGraceMs, 0L, "drainGraceMs");
      long now = System.currentTimeMillis();
      HandoverStarted started =
          router
              .handovers()
              .start(
                  new HandoverRequest(
                      SERVICE,
                      replacement(address, now),
                      HandoverReason.ROTATION,
                      HandoverMode.ACK_BARRIER,
                      now + ackDeadlineMs,
                      drainGraceMs),
                  now);
      Map<String, Object> fields = new LinkedHashMap<>();
      fields.put("handoverId", started.handoverId());
      fields.put("generation", started.endpoint().generation());
      fields.put("endpoint", started.endpoint().endpoint());
      fields.put("ackDeadline", now + ackDeadlineMs);
      return Response.text(200, JSON_TYPE, Json.stringify(fields));
    } catch (IllegalArgumentException e) {
      return Response.text(400, e.getMessage());
    }
  }

  private static void requireBounded(long value, long minimum, String field) {
    if (value < minimum || value > ACK_DEADLINE_LIMIT_MILLIS) {
      throw new IllegalArgumentException(
          field
              + " must be between "
              + minimum
              + " and "
              + ACK_DEADLINE_LIMIT_MILLIS
              + ": "
              + value);
    }
  }

  private static Endpoint replacement(String address, long now) {
    return new Endpoint(
        SERVICE,
        GADGET,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        now,
        now + ENDPOINT_LIFETIME_MILLIS,
        EndpointHealth.HEALTHY,
        now + LEASE_LIFETIME_MILLIS,
        Optional.empty(),
        List.of());
  }

  private static Response handleState(
      Request request, RouterHandler router, List<HandoverRetirement> retirements, EventHub hub) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", SERVICE);
    fields.put("agentConnected", router.agents().isConnected(GADGET));
    fields.put("subscribers", hub.subscribersFor(SERVICE).size());
    Optional<Endpoint> endpoint = router.agents().endpoints().findByService(SERVICE);
    fields.put("generation", endpoint.map(Endpoint::generation).orElse(0L));
    fields.put("endpoint", endpoint.map(Endpoint::endpoint).orElse(""));
    fields.put("fallback", endpoint.flatMap(Endpoint::fallback).orElse(""));
    fields.put("retirements", retirementFields(retirements));
    return Response.text(200, JSON_TYPE, Json.stringify(fields));
  }

  private static List<Map<String, Object>> retirementFields(List<HandoverRetirement> retirements) {
    List<Map<String, Object>> rendered = new ArrayList<>();
    for (HandoverRetirement retirement : retirements) {
      Map<String, Object> fields = new LinkedHashMap<>();
      fields.put("handoverId", retirement.handoverId());
      fields.put("service", retirement.service());
      fields.put("oldGeneration", retirement.oldGeneration());
      fields.put("newGeneration", retirement.newGeneration());
      fields.put("reason", retirement.reason().wireValue());
      fields.put("missingSubscribers", retirement.missingSubscribers());
      fields.put("acknowledgements", acknowledgementFields(retirement.acknowledgements()));
      rendered.add(fields);
    }
    return rendered;
  }

  private static List<Map<String, Object>> acknowledgementFields(
      List<Acknowledgement> acknowledgements) {
    List<Map<String, Object>> rendered = new ArrayList<>();
    for (Acknowledgement acknowledgement : acknowledgements) {
      Map<String, Object> fields = new LinkedHashMap<>();
      fields.put("subscriberId", acknowledgement.subscriberId());
      fields.put("activeSessionsOnOld", acknowledgement.activeSessionsOnOld());
      fields.put("acknowledgedAt", acknowledgement.acknowledgedAt());
      rendered.add(fields);
    }
    return rendered;
  }

  private static void close(HttpServer server, Path directory) {
    try {
      server.close();
    } catch (IOException ignored) {
      // Process is exiting; nothing else to clean up.
    }
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    } catch (IOException ignored) {
      // Process is exiting; temp files may already be gone.
    }
  }

  /** Serializes the sqlite3 CLI fixture across concurrent HTTP/WebSocket threads. */
  private static final class SerializedSqlDatabase implements SqlDatabase {
    private final SqlDatabase delegate;

    SerializedSqlDatabase(SqlDatabase delegate) {
      this.delegate = delegate;
    }

    @Override
    public synchronized int execute(String sql, List<String> arguments) {
      return delegate.execute(sql, arguments);
    }

    @Override
    public synchronized List<SqlRow> query(String sql, List<String> arguments) {
      return delegate.query(sql, arguments);
    }

    @Override
    public synchronized <T> T transaction(Supplier<T> work) {
      return delegate.transaction(work);
    }
  }
}
