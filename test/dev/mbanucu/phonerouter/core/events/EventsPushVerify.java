package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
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
import java.util.List;
import java.util.Optional;

/** Fixture server for scripts/verify-events-push.sh: /_events plus a local flip trigger. */
public final class EventsPushVerify {
  private static final String TOKEN = "verify-events-push-token";
  private static final String FLIP_PATH = "/_verify/flip";
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-events-push-verify");
    SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("verify.db"));
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget("laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    EventHub hub = new EventHub();
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database, hub);
    endpoints.flip(endpoint("https://herdr.example"));
    TokenVerifier verifier = TOKEN::equals;
    RouterHandler router =
        new RouterHandler(
            database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier, hub);
    TokenAuth secured = new TokenAuth(router, verifier);
    HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(), 0, request -> route(request, secured, endpoints));
    Runtime.getRuntime().addShutdownHook(new Thread(() -> close(server, directory)));
    server.start();
    System.out.println("READY " + server.port() + " " + TOKEN);
    System.out.flush();
    Thread.currentThread().join();
  }

  private static Response route(
      Request request, HttpServer.Handler secured, SqliteEndpointDao endpoints) throws Exception {
    if ("POST".equals(request.method()) && FLIP_PATH.equals(request.path())) {
      Endpoint stored = endpoints.flip(endpoint("https://herdr-rotated.example"));
      return Response.text(200, "application/json; charset=utf-8", stored.toJson());
    }
    return secured.handle(request);
  }

  private static Endpoint endpoint(String address) {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of(new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT)));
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
