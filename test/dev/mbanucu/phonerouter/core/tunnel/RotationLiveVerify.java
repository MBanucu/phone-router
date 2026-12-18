package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Live loop verification for tunnel rotation: a fake provider with a forced 5-second lifetime
 * rotates through a real directory server while the script resolves and fetches continuously.
 */
public final class RotationLiveVerify {
  private static final String TOKEN = "verify-rotation-token";
  private static final String SERVICE = "rotating";
  private static final String BODY = "rotation-dummy-ok";
  private static final Duration FORCED_LIFETIME = Duration.ofSeconds(5);
  private static final long TICK_MILLIS = 200L;
  private static final long POLL_MILLIS = 100L;
  private static final long TIMEOUT_MILLIS = FORCED_LIFETIME.toMillis() + 25_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-rotation-verify");
    SqlDatabase database =
        new SerializedSqlDatabase(new SqliteCliDatabase(directory.resolve("verify.db")));
    List<FakeLocalPlugin> plugins = new CopyOnWriteArrayList<>();
    AtomicInteger created = new AtomicInteger();
    Thread rotationThread = null;
    RouterHandler router = null;
    HttpServer server = null;
    try {
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      TunnelProviderRegistry registry = new TunnelProviderRegistry();
      registry.registerFactory(() -> {
        FakeLocalPlugin plugin = new FakeLocalPlugin(created.incrementAndGet());
        plugins.add(plugin);
        return plugin;
      });
      TokenVerifier verifier = TOKEN::equals;
      router =
          new RouterHandler(
              database,
              new TokenBucketRateLimiter(100_000, 100_000.0, System::nanoTime),
              verifier,
              new EventHub(),
              registry);
      server = new HttpServer(InetAddress.getLoopbackAddress(), 0, new TokenAuth(router, verifier));
      server.start();
      System.out.println("FORCED_LIFETIME_MS " + FORCED_LIFETIME.toMillis());
      verifyThroughServer(server.port(), router, plugins);
    } finally {
      router.tunnels().stopAll();
      server.close();
      deleteRecursively(directory);
    }
  }

  private static void verifyThroughServer(
      int port, RouterHandler router, List<FakeLocalPlugin> plugins) throws Exception {
    ManagedService config =
        new ManagedService(
            SERVICE,
            8080,
            new ProviderStrategy(
                List.of(TunnelProvider.CLOUDFLARE_QUICK),
                new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
    LocalResponse created = request(port, "POST", "/_admin/services", config.toJson());
    System.out.println("CREATE " + created.status() + " " + created.body());
    require(created.status() == 201, "expected 201 from admin config, got " + created.status());

    FakeLocalPlugin oldPlugin = startedPlugins(plugins).get(0);
    long dueAt = router.tunnels().rotationDueAt(SERVICE).orElseThrow();
    System.out.println(
        "DUE_AFTER_MS "
            + (dueAt - oldPlugin.startedAtMillis())
            + " (acquire formula 85% of "
            + FORCED_LIFETIME.toSeconds()
            + "s)");

    Thread rotationThread = startRotationThread(router);
    long startedAt = System.currentTimeMillis();
    long resolveOk = 0;
    long fetchOk = 0;
    long resolveFailed = 0;
    long fetchFailed = 0;
    String lastEndpoint = "";
    long lastGeneration = 0;
    try {
      while (System.currentTimeMillis() - startedAt < TIMEOUT_MILLIS) {
        LocalResponse resolved = request(port, "GET", "/_resolve/" + SERVICE, null);
        if (resolved.status() != 200) {
          resolveFailed++;
        } else {
          resolveOk++;
          JsonObject lookup = JsonObject.parse(resolved.body());
          lastEndpoint = lookup.requireString("endpoint");
          lastGeneration = lookup.requireLong("generation");
          if (fetch(lastEndpoint)) {
            fetchOk++;
          } else {
            fetchFailed++;
          }
        }
        List<FakeLocalPlugin> started = startedPlugins(plugins);
        if (started.size() >= 2
            && lastGeneration >= 2
            && started.get(0).stopCount() > 0
            && !resolved.body().contains("\"fallback\"")) {
          break;
        }
        Thread.sleep(POLL_MILLIS);
      }
    } finally {
      rotationThread.interrupt();
      rotationThread.join(2000L);
    }

    long elapsed = System.currentTimeMillis() - startedAt;
    List<FakeLocalPlugin> started = startedPlugins(plugins);
    LocalResponse finalResolve = request(port, "GET", "/_resolve/" + SERVICE, null);
    JsonObject finalLookup = JsonObject.parse(finalResolve.body());
    System.out.println("ELAPSED_MS " + elapsed);
    System.out.println("RESOLVES_OK " + resolveOk + " RESOLVES_FAILED " + resolveFailed);
    System.out.println("FETCHES_OK " + fetchOk + " FETCHES_FAILED " + fetchFailed);
    System.out.println(
        "GENERATION "
            + finalLookup.requireLong("generation")
            + " ENDPOINT "
            + finalLookup.requireString("endpoint"));
    require(started.size() >= 2, "expected a replacement tunnel to start");
    FakeLocalPlugin old = started.get(0);
    FakeLocalPlugin replacement = started.get(1);
    require(old.stopCount() > 0, "old tunnel must be stopped after retirement");
    require(replacement.stopCount() == 0, "replacement tunnel must stay running");
    require(old.startedAtMillis() > 0, "old tunnel start time recorded");
    require(elapsed >= dueAt - startedAt, "rotation ran before the acquire deadline");
    require(resolveFailed == 0, "expected zero failed resolves, got " + resolveFailed);
    require(fetchFailed == 0, "expected zero failed fetches, got " + fetchFailed);
    require(resolveOk > 0 && fetchOk > 0, "expected continuous successful resolves and fetches");
    require(finalLookup.requireLong("generation") >= 2, "expected generation 2 after rotation");
    require(finalLookup.optionalString("fallback").isEmpty(), "fallback must clear on retirement");
    require(
        !finalLookup.requireString("endpoint").equals(old.address()),
        "expected a new endpoint after rotation");
    System.out.println("LIVE VERIFY OK");
  }

  private static Thread startRotationThread(RouterHandler router) {
    Thread thread =
        new Thread(
            () -> {
              while (!Thread.currentThread().isInterrupted()) {
                try {
                  router.rotation().tick(System.currentTimeMillis());
                } catch (RuntimeException error) {
                  error.printStackTrace(System.err);
                  return;
                }
                try {
                  Thread.sleep(TICK_MILLIS);
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  return;
                }
              }
            },
            "rotation-verify-loop");
    thread.setDaemon(true);
    thread.start();
    return thread;
  }

  private static List<FakeLocalPlugin> startedPlugins(List<FakeLocalPlugin> plugins) {
    return plugins.stream().filter(plugin -> plugin.startedAtMillis() > 0).toList();
  }

  private static boolean fetch(String address) {
    HttpURLConnection connection = null;
    try {
      connection = (HttpURLConnection) URI.create(address).toURL().openConnection();
      connection.setConnectTimeout(1000);
      connection.setReadTimeout(1000);
      connection.setUseCaches(false);
      int status = connection.getResponseCode();
      InputStream stream =
          status >= 400 ? connection.getErrorStream() : connection.getInputStream();
      String body = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      return status == 200 && body.contains(BODY);
    } catch (IOException error) {
      return false;
    } finally {
      if (connection != null) {
        connection.disconnect();
      }
    }
  }

  private static LocalResponse request(int port, String method, String path, String body)
      throws IOException {
    HttpURLConnection connection =
        (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
    connection.setRequestMethod(method);
    connection.setRequestProperty("Authorization", "Bearer " + TOKEN);
    if (body != null) {
      connection.setDoOutput(true);
      connection.setRequestProperty("Content-Type", "application/json");
      connection.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
    }
    int status = connection.getResponseCode();
    InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
    String text = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    connection.disconnect();
    return new LocalResponse(status, text);
  }

  private static final class FakeLocalPlugin implements TunnelProviderPlugin {
    private static final TunnelCapabilities CAPABILITIES =
        new TunnelCapabilities(
            EnumSet.of(TunnelProtocol.HTTP),
            AddressShape.PUBLIC_URL,
            Optional.of(FORCED_LIFETIME),
            true,
            false,
            Set.of(TunnelAuth.NONE),
            RunnerRequirement.embedded(),
            "verify forced 2 min lifetime");

    private final int sequence;
    private final AtomicInteger stopCount = new AtomicInteger();
    private volatile long startedAtMillis;
    private volatile String address = "";
    private volatile EndpointHealth health = EndpointHealth.UNKNOWN;
    private HttpServer server;

    FakeLocalPlugin(int sequence) {
      this.sequence = sequence;
    }

    long startedAtMillis() {
      return startedAtMillis;
    }

    int stopCount() {
      return stopCount.get();
    }

    String address() {
      return address;
    }

    @Override
    public TunnelProvider id() {
      return TunnelProvider.CLOUDFLARE_QUICK;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return CAPABILITIES;
    }

    @Override
    public synchronized TunnelEndpoint start(int localPort) {
      if (server != null) {
        throw new IllegalStateException("fake tunnel already running");
      }
      try {
        HttpServer started =
            new HttpServer(
                InetAddress.getLoopbackAddress(), 0, request -> Response.text(200, BODY));
        started.start();
        server = started;
      } catch (IOException error) {
        throw new TunnelStartupException(
            "fake tunnel " + sequence + " failed to bind: " + error.getMessage());
      }
      long now = System.currentTimeMillis();
      startedAtMillis = now;
      address = "http://127.0.0.1:" + server.port();
      health = EndpointHealth.HEALTHY;
      return new TunnelEndpoint(
          TunnelProvider.CLOUDFLARE_QUICK, address, Optional.of(now + FORCED_LIFETIME.toMillis()));
    }

    @Override
    public EndpointHealth health() {
      return health;
    }

    @Override
    public synchronized void stop() {
      stopCount.incrementAndGet();
      HttpServer running = server;
      server = null;
      health = EndpointHealth.UNKNOWN;
      if (running != null) {
        try {
          running.close();
        } catch (IOException error) {
          throw new IllegalStateException(
              "fake tunnel " + sequence + " failed to close: " + error.getMessage(), error);
        }
      }
    }
  }

  /** The sqlite3 CLI fixture opens one process per query, so serialize access during the loop. */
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

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private record LocalResponse(int status, String body) {}
}
