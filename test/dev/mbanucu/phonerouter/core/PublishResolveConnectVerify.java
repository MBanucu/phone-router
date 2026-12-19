package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.resolution.ResolutionRoutes;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Fixture directory for scripts/verify-publish-resolve-connect.sh: real publish, agent on-demand
 * lease and resolution wiring with a fake tunnel URL rewritten to the loopback origin so the
 * resolver/local-proxy data path stays deterministic without a public tunnel.
 */
public final class PublishResolveConnectVerify {
  private static final String TOKEN = "verify-publish-resolve-connect-token";
  private static final String GADGET = "publisher-a";
  private static final String STATE_PATH = "/_verify/state";
  private static final String JSON_TYPE = "application/json; charset=utf-8";
  private static final long SWEEP_INTERVAL_MILLIS = 20L;

  public static void main(String[] args) throws Exception {
    if (args.length != 1) {
      throw new IllegalArgumentException("origin URL argument is required");
    }
    String originUrl = args[0];
    Path directory = Files.createTempDirectory("phone-router-publish-resolve-connect");
    SqlDatabase database =
        new SerializedSqlDatabase(new SqliteCliDatabase(directory.resolve("verify.db")));
    initialize(database);
    EventHub hub = new EventHub();
    TokenVerifier verifier = TOKEN::equals;
    RouterHandler router =
        new RouterHandler(
            database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier, hub);
    startSweeper(router);
    TokenAuth secured = new TokenAuth(router, verifier);
    AtomicReference<String> originalEndpoint = new AtomicReference<>("");
    AtomicInteger rewrites = new AtomicInteger();
    HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(),
            0,
            request -> route(request, secured, router, originUrl, originalEndpoint, rewrites));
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
  }

  private static void startSweeper(RouterHandler router) {
    Thread sweeper =
        new Thread(
            () -> {
              while (true) {
                long now = System.currentTimeMillis();
                router.handovers().sweep(now);
                router.tick(now);
                try {
                  Thread.sleep(SWEEP_INTERVAL_MILLIS);
                } catch (InterruptedException e) {
                  return;
                }
              }
            },
            "publish-resolve-connect-sweeper");
    sweeper.setDaemon(true);
    sweeper.start();
  }

  private static Response route(
      Request request,
      TokenAuth secured,
      RouterHandler router,
      String originUrl,
      AtomicReference<String> originalEndpoint,
      AtomicInteger rewrites)
      throws Exception {
    if (STATE_PATH.equals(request.path())) {
      return handleState(request, originalEndpoint, rewrites);
    }
    Response response = secured.handle(request);
    if (!ResolutionRoutes.handles(request.path()) || response.status() != 200) {
      return response;
    }
    return rewriteEndpoint(response, originUrl, originalEndpoint, rewrites);
  }

  private static Response handleState(
      Request request, AtomicReference<String> originalEndpoint, AtomicInteger rewrites) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("originalEndpoint", originalEndpoint.get());
    fields.put("rewrites", rewrites.get());
    return Response.text(200, JSON_TYPE, Json.stringify(fields));
  }

  private static Response rewriteEndpoint(
      Response response,
      String originUrl,
      AtomicReference<String> originalEndpoint,
      AtomicInteger rewrites) {
    Object parsed = Json.parse(new String(response.body(), StandardCharsets.UTF_8));
    if (!(parsed instanceof Map<?, ?>)) {
      return response;
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> fields = (Map<String, Object>) parsed;
    Object endpoint = fields.get("endpoint");
    if (!(endpoint instanceof String)) {
      return response;
    }
    originalEndpoint.set((String) endpoint);
    fields.put("endpoint", originUrl);
    rewrites.incrementAndGet();
    return Response.text(200, JSON_TYPE, Json.stringify(fields));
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
