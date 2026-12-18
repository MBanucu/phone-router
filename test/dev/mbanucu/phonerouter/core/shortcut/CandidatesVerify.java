package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.events.EventHub;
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
import java.util.concurrent.CopyOnWriteArrayList;

/** Fixture server for scripts/verify-candidates.sh: /_resolve plus hotspot toggle triggers. */
public final class CandidatesVerify {
  private static final String TOKEN = "verify-candidates-token";
  private static final String HOTSPOT_ON_PATH = "/_verify/hotspot-on";
  private static final String HOTSPOT_OFF_PATH = "/_verify/hotspot-off";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-candidates-verify");
    SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("verify.db"));
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget("laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    EventHub hub = new EventHub();
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database, hub);
    endpoints.flip(endpoint());
    List<NetworkAddress> addresses = new CopyOnWriteArrayList<>();
    CandidateSourceRegistry sources = new CandidateSourceRegistry();
    sources.register(new InterfaceCandidateSource(() -> List.copyOf(addresses), 30));
    CandidatePublisher candidates = new CandidatePublisher(sources);
    EndpointCandidatePublisher publisher = new EndpointCandidatePublisher(endpoints, candidates);
    TokenVerifier verifier = TOKEN::equals;
    RouterHandler router =
        new RouterHandler(
            database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier, hub);
    HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(),
            0,
            request -> route(request, router, publisher, addresses));
    Runtime.getRuntime().addShutdownHook(new Thread(() -> close(server, directory)));
    server.start();
    System.out.println("READY " + server.port() + " " + TOKEN);
    System.out.flush();
    Thread.currentThread().join();
  }

  private static Response route(
      Request request,
      RouterHandler router,
      EndpointCandidatePublisher publisher,
      List<NetworkAddress> addresses)
      throws Exception {
    if ("POST".equals(request.method()) && HOTSPOT_ON_PATH.equals(request.path())) {
      addresses.clear();
      addresses.add(new NetworkAddress("swlan0", "192.168.43.10", false, false));
      return toggle(router, publisher);
    }
    if ("POST".equals(request.method()) && HOTSPOT_OFF_PATH.equals(request.path())) {
      addresses.clear();
      return toggle(router, publisher);
    }
    return router.handle(request);
  }

  private static Response toggle(RouterHandler router, EndpointCandidatePublisher publisher) {
    Endpoint updated = publisher.sync("herdr", 7681, System.currentTimeMillis()).orElseThrow();
    return Response.text(200, "application/json; charset=utf-8", updated.toJson());
  }

  private static Endpoint endpoint() {
    long now = System.currentTimeMillis();
    long expiresAt = now + 3_600_000L;
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        now,
        expiresAt,
        EndpointHealth.HEALTHY,
        expiresAt,
        Optional.empty(),
        List.of(new Candidate(CandidateKind.TUNNEL, "https://herdr.example", 3600, expiresAt)));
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
