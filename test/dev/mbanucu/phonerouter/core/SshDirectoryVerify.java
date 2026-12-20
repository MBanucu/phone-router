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
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.PublishedName;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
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
import java.util.function.Supplier;

/**
 * Fixture directory for scripts/verify-ssh-directory.sh: real publish, agent admission, tcp://
 * endpoint lease, resolution and rotate-now wiring on loopback. The fixture maps the fake tunnel
 * endpoint host to its loopback forwarder from the provided map directory and exposes that
 * forwarder as the lease endpoint and a direct loopback candidate.
 */
public final class SshDirectoryVerify {
  private static final String TOKEN = "verify-ssh-directory-token";
  private static final String GADGET = "publisher-ssh";
  private static final String SERVICE = "ssh.dir";
  private static final String LEGACY_SERVICE = "ssh-termux";
  private static final String ROTATE_PATH = "/_verify/rotate";
  private static final String PUBLISHED_PATH = "/_verify/published";
  private static final String JSON_TYPE = "application/json; charset=utf-8";
  private static final long SWEEP_INTERVAL_MILLIS = 20L;
  private static final long ROTATE_DEADLINE_MILLIS = 15_000L;
  private static final long CANDIDATE_TTL_MILLIS = 300_000L;

  public static void main(String[] args) throws Exception {
    if (args.length != 1) {
      throw new IllegalArgumentException("tunnel map directory argument is required");
    }
    Path mapDirectory = Path.of(args[0]);
    Path directory = Files.createTempDirectory("phone-router-ssh-directory");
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
    HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(),
            0,
            request -> route(request, secured, router, mapDirectory, database));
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
        .create(new Gadget(GADGET, Provider.TERMUX, Optional.of(GadgetToken.hash(TOKEN))));
    new SqliteRouteDao(database).create(legacyRoute());
  }

  private static Route legacyRoute() {
    return new Route(
        LEGACY_SERVICE,
        Provider.TERMUX,
        Protocol.SSH,
        "/" + LEGACY_SERVICE,
        "tcp://127.0.0.1:8022",
        AuthMode.SERVICE_OWN_AUTH,
        RouteStatus.ACTIVE,
        TunnelProvider.PINGGY,
        ResolutionMode.DIRECTORY,
        TunnelOwner.SERVICE,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "legacy SSH rollback route");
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
            "ssh-directory-verify-sweeper");
    sweeper.setDaemon(true);
    sweeper.start();
  }

  private static Response route(
      Request request,
      TokenAuth secured,
      RouterHandler router,
      Path mapDirectory,
      SqlDatabase database)
      throws Exception {
    if (ROTATE_PATH.equals(request.path())) {
      return handleRotate(request, router);
    }
    if (PUBLISHED_PATH.equals(request.path())) {
      return handlePublished(request, database);
    }
    Response response = secured.handle(request);
    if (!ResolutionRoutes.handles(request.path()) || response.status() != 200) {
      return response;
    }
    return mapLeaseToLoopback(response, mapDirectory);
  }

  private static Response handlePublished(Request request, SqlDatabase database) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    List<String> items =
        new SqlitePublishedNameDao(database)
            .findAll().stream().map(SshDirectoryVerify::publishedJson).toList();
    return Response.text(200, JSON_TYPE, "[" + String.join(",", items) + "]");
  }

  private static String publishedJson(PublishedName published) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("name", published.name());
    fields.put("origin", published.origin());
    fields.put("gadget", published.gadget());
    fields.put("generation", published.generation());
    fields.put("expiresAt", published.expiresAt());
    return Json.stringify(fields);
  }

  private static Response handleRotate(Request request, RouterHandler router) {
    if (!"POST".equals(request.method())) {
      return Response.methodNotAllowed("POST");
    }
    try {
      long now = System.currentTimeMillis();
      RouteRotation rotation = router.rotateService(SERVICE, now, now + ROTATE_DEADLINE_MILLIS);
      Map<String, Object> fields = new LinkedHashMap<>();
      fields.put("route", rotation.route());
      fields.put("managedRotated", rotation.managedRotated());
      fields.put("agentOrdered", rotation.agentOrdered());
      return Response.text(200, JSON_TYPE, Json.stringify(fields));
    } catch (RuntimeException error) {
      return Response.text(409, error.getMessage());
    }
  }

  private static Response mapLeaseToLoopback(Response response, Path mapDirectory) {
    Object parsed = Json.parse(new String(response.body(), StandardCharsets.UTF_8));
    if (!(parsed instanceof Map<?, ?>)) {
      return response;
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> fields = (Map<String, Object>) parsed;
    Object endpoint = fields.get("endpoint");
    if (!(endpoint instanceof String) || !((String) endpoint).startsWith("tcp://")) {
      return response;
    }
    String host = hostOf((String) endpoint);
    if (host.isEmpty()) {
      return response;
    }
    String localPort = readMappedPort(mapDirectory, host);
    if (localPort.isEmpty()) {
      return response;
    }
    String localAddress = "127.0.0.1:" + localPort;
    fields.put("endpoint", "tcp://" + localAddress);
    long expiresAt = ((Number) fields.get("expiresAt")).longValue();
    Map<String, Object> candidate = new LinkedHashMap<>();
    candidate.put("kind", "loopback");
    candidate.put("address", localAddress);
    candidate.put("ttl", CANDIDATE_TTL_MILLIS);
    candidate.put("expiresAt", expiresAt);
    fields.put("candidates", List.of(candidate));
    return Response.text(200, JSON_TYPE, Json.stringify(fields));
  }

  private static String hostOf(String endpoint) {
    String authority = endpoint.substring("tcp://".length());
    int colon = authority.lastIndexOf(':');
    return colon > 0 ? authority.substring(0, colon) : "";
  }

  private static String readMappedPort(Path mapDirectory, String host) {
    try {
      return Files.readString(mapDirectory.resolve(host + ".port")).trim();
    } catch (IOException missingMapping) {
      return "";
    }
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
