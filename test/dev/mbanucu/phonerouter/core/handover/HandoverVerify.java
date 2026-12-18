package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Fixture server for scripts/verify-handover.sh: /_events plus handover trigger routes. */
public final class HandoverVerify {
  private static final String TOKEN = "verify-handover-token";
  private static final String GADGET = "laptop-agent";
  private static final String SERVICE = "herdr";
  private static final String HANDOVER_PATH = "/_verify/handover";
  private static final String ENDPOINT_PATH = "/_verify/endpoint/" + SERVICE;
  private static final String SUBSCRIBERS_PATH = "/_verify/subscribers";
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;
  private static final long SWEEP_INTERVAL_MILLIS = 20L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-handover-verify");
    SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("verify.db"));
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    SqliteEndpointDao queryEndpoints = new SqliteEndpointDao(database);
    queryEndpoints.flip(endpoint("https://herdr.example"));
    EventHub hub = new EventHub();
    TokenVerifier verifier = TOKEN::equals;
    RouterHandler router =
        new RouterHandler(
            database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier, hub);
    TokenAuth secured = new TokenAuth(router, verifier);
    startSweeper(router.handovers());
    HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(),
            0,
            request -> route(request, secured, router, queryEndpoints, hub));
    Runtime.getRuntime().addShutdownHook(new Thread(() -> close(server, directory)));
    server.start();
    System.out.println("READY " + server.port() + " " + TOKEN);
    System.out.flush();
    Thread.currentThread().join();
  }

  private static void startSweeper(HandoverCoordinator handovers) {
    Thread sweeper =
        new Thread(
            () -> {
              while (true) {
                handovers.sweep(System.currentTimeMillis());
                try {
                  Thread.sleep(SWEEP_INTERVAL_MILLIS);
                } catch (InterruptedException e) {
                  return;
                }
              }
            },
            "handover-deadline-sweeper");
    sweeper.setDaemon(true);
    sweeper.start();
  }

  private static Response route(
      Request request,
      HttpServer.Handler secured,
      RouterHandler router,
      SqliteEndpointDao queryEndpoints,
      EventHub hub)
      throws Exception {
    if (HANDOVER_PATH.equals(request.path())) {
      return handleHandover(request, router);
    }
    if (ENDPOINT_PATH.equals(request.path())) {
      return handleEndpoint(request, queryEndpoints);
    }
    if (SUBSCRIBERS_PATH.equals(request.path())) {
      return handleSubscribers(request, hub);
    }
    return secured.handle(request);
  }

  private static Response handleSubscribers(Request request, EventHub hub) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("subscribers", hub.subscribersFor(SERVICE).size());
    return Response.text(200, "application/json; charset=utf-8", Json.stringify(fields));
  }

  private static Response handleHandover(Request request, RouterHandler router) {
    if (!"POST".equals(request.method())) {
      return Response.methodNotAllowed("POST");
    }
    try {
      JsonObject body = JsonObject.parse(request.bodyText());
      String address = body.requireString("endpoint");
      long ackDeadlineMs = body.requireLong("ackDeadlineMs");
      long drainGraceMs = body.requireLong("drainGraceMs");
      HandoverReason reason =
          HandoverReason.fromWire(body.optionalString("reason").orElse("rotation"));
      HandoverMode mode = HandoverMode.fromWire(body.optionalString("mode").orElse("ack-barrier"));
      long now = System.currentTimeMillis();
      HandoverStarted started =
          router
              .handovers()
              .start(
                  new HandoverRequest(
                      SERVICE, endpoint(address), reason, mode, now + ackDeadlineMs, drainGraceMs),
                  now);
      Map<String, Object> fields = new LinkedHashMap<>();
      fields.put("handoverId", started.handoverId());
      fields.put("generation", started.endpoint().generation());
      fields.put("endpoint", started.endpoint().endpoint());
      fields.put("state", started.state().name());
      return Response.text(200, "application/json; charset=utf-8", Json.stringify(fields));
    } catch (IllegalArgumentException e) {
      return Response.text(400, e.getMessage());
    }
  }

  private static Response handleEndpoint(Request request, SqliteEndpointDao endpoints) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    return endpoints
        .findByService(SERVICE)
        .map(endpoint -> Response.text(200, "application/json; charset=utf-8", endpoint.toJson()))
        .orElseGet(() -> Response.text(404, "Not Found"));
  }

  private static Endpoint endpoint(String address) {
    return new Endpoint(
        SERVICE,
        GADGET,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of());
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
}
