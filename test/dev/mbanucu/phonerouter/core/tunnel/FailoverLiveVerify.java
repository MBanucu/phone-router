package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Live check: runs two scripted tunnel processes behind the admin API, kills the primary tunnel
 * process, and verifies the supervisor fails over to the next provider with a new endpoint under
 * the same stable service name.
 */
public final class FailoverLiveVerify {
  private static final String TOKEN = "verify-failover-token";
  private static final String SERVICE = "live-failover";
  private static final String BODY = "failover-dummy-ok";
  private static final Duration MONITOR_INTERVAL = Duration.ofMillis(50);
  private static final Duration RESOLVE_TIMEOUT = Duration.ofSeconds(20);
  private static final long POLL_MILLIS = 100L;

  public static void main(String[] args) throws Exception {
    try (ServerSocket primary = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
        ServerSocket backup = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
      startServer(primary, "primary-dummy");
      startServer(backup, "backup-dummy");
      verify(primary.getLocalPort(), backup.getLocalPort());
    }
  }

  private static void verify(int primaryPort, int backupPort) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-failover-verify");
    String primaryEndpoint = "http://127.0.0.1:" + primaryPort;
    String backupEndpoint = "http://127.0.0.1:" + backupPort;
    Path primaryPid = directory.resolve("primary.pid");
    try {
      SqliteCliDatabase cliDatabase = new SqliteCliDatabase(directory.resolve("verify.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        cliDatabase.execute(statement, List.of());
      }
      SqlDatabase database = new SynchronizedDatabase(cliDatabase);
      TunnelProviderRegistry registry = new TunnelProviderRegistry();
      registry.register(
          new ScriptTunnelPlugin(
              TunnelProvider.CLOUDFLARE_QUICK,
              script(directory.resolve("primary.sh"), primaryPid, primaryEndpoint)));
      registry.register(
          new ScriptTunnelPlugin(
              TunnelProvider.PINGGY,
              script(
                  directory.resolve("backup.sh"),
                  directory.resolve("backup.pid"),
                  backupEndpoint)));
      TokenVerifier verifier = TOKEN::equals;
      RouterHandler router = new RouterHandler(database, verifier, registry);
      HttpServer server =
          new HttpServer(InetAddress.getLoopbackAddress(), 0, new TokenAuth(router, verifier));
      router.tunnels().startMonitoring(MONITOR_INTERVAL);
      server.start();
      try {
        verifyThroughServer(server.port(), primaryEndpoint, backupEndpoint, primaryPid);
      } finally {
        router.tunnels().stopMonitoring();
        router.tunnels().stopAll();
        server.close();
      }
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void verifyThroughServer(
      int port, String primaryEndpoint, String backupEndpoint, Path primaryPidFile)
      throws Exception {
    ManagedService config =
        new ManagedService(
            SERVICE,
            Integer.parseInt(primaryEndpoint.substring(primaryEndpoint.lastIndexOf(':') + 1)),
            new ProviderStrategy(
                List.of(TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY),
                new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));

    LocalResponse created = request(port, "POST", "/_admin/services", config.toJson());
    System.out.println("CREATE " + created.status() + " " + created.body());
    require(created.status() == 201, "expected 201 from admin config, got " + created.status());

    JsonObject primary = resolve(port);
    long primaryGeneration = primary.requireLong("generation");
    System.out.println(
        "PRIMARY provider="
            + primary.requireString("provider")
            + " endpoint="
            + primary.requireString("endpoint")
            + " generation="
            + primaryGeneration);
    require(
        "cloudflare-quick".equals(primary.requireString("provider")),
        "expected cloudflare-quick primary");
    require(primaryEndpoint.equals(primary.requireString("endpoint")), "unexpected primary URL");

    long pid = Long.parseLong(Files.readString(primaryPidFile).strip());
    boolean killed = ProcessHandle.of(pid).map(ProcessHandle::destroyForcibly).orElse(false);
    System.out.println("KILLED pid=" + pid + " killed=" + killed);
    require(killed, "could not kill primary tunnel process");

    JsonObject replacement = awaitReplacement(port, backupEndpoint);
    System.out.println(
        "NEW provider="
            + replacement.requireString("provider")
            + " endpoint="
            + replacement.requireString("endpoint")
            + " generation="
            + replacement.requireLong("generation"));
    require("pinggy".equals(replacement.requireString("provider")), "expected pinggy failover");
    require(backupEndpoint.equals(replacement.requireString("endpoint")), "unexpected backup URL");
    require(
        replacement.requireLong("generation") > primaryGeneration,
        "expected a newer generation after failover");
    require(SERVICE.equals(replacement.requireString("service")), "service name must stay stable");
    System.out.println("STABLE_NAME service=" + SERVICE);
    System.out.println("FAILOVER VERIFY OK");
  }

  private static JsonObject resolve(int port) throws IOException {
    LocalResponse response = request(port, "GET", "/_resolve/" + SERVICE, null);
    require(response.status() == 200, "expected 200 from resolve, got " + response.status());
    return JsonObject.parse(response.body());
  }

  private static JsonObject awaitReplacement(int port, String backupEndpoint) throws Exception {
    long deadline = System.nanoTime() + RESOLVE_TIMEOUT.toNanos();
    IOException last = null;
    while (System.nanoTime() < deadline) {
      try {
        LocalResponse response = request(port, "GET", "/_resolve/" + SERVICE, null);
        if (response.status() == 200) {
          JsonObject resolved = JsonObject.parse(response.body());
          if ("pinggy".equals(resolved.requireString("provider"))
              && backupEndpoint.equals(resolved.requireString("endpoint"))) {
            return resolved;
          }
        } else {
          last = new IOException("resolve status " + response.status());
        }
      } catch (IOException | IllegalArgumentException error) {
        last = error instanceof IOException io ? io : new IOException(error);
      }
      Thread.sleep(POLL_MILLIS);
    }
    throw last != null ? last : new IOException("no failover endpoint after kill");
  }

  private static Path script(Path path, Path pidFile, String endpoint) throws IOException {
    Files.writeString(
        path,
        "#!/bin/sh\n"
            + "echo $$ > '"
            + pidFile
            + "'\n"
            + "echo '"
            + endpoint
            + "'\n"
            + "exec sleep 300\n",
        StandardCharsets.UTF_8);
    return path;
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

  private static void startServer(ServerSocket server, String name) {
    Thread worker = new Thread(() -> serve(server), name);
    worker.setDaemon(true);
    worker.start();
  }

  private static void serve(ServerSocket dummy) {
    while (!dummy.isClosed()) {
      try (Socket socket = dummy.accept()) {
        BufferedReader request =
            new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        String line;
        while ((line = request.readLine()) != null && !line.isEmpty()) {
          // Consume request line and headers before replying.
        }
        String response =
            "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                + BODY.length()
                + "\r\nConnection: close\r\n\r\n"
                + BODY;
        socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
      } catch (IOException error) {
        if (!dummy.isClosed()) {
          System.err.println("dummy server: " + error);
        }
      }
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private record LocalResponse(int status, String body) {}

  /** Serializes the single-session sqlite3 CLI database for monitor and HTTP threads. */
  private static final class SynchronizedDatabase implements SqlDatabase {
    private final SqliteCliDatabase delegate;

    SynchronizedDatabase(SqliteCliDatabase delegate) {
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

  /** Tunnel provider plugin backed by a real ProcessRunner shell script. */
  private static final class ScriptTunnelPlugin implements TunnelProviderPlugin {
    private final TunnelProvider id;
    private final Path script;
    private ProcessRunner runner;

    ScriptTunnelPlugin(TunnelProvider id, Path script) {
      this.id = id;
      this.script = script;
    }

    @Override
    public TunnelProvider id() {
      return id;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP),
          AddressShape.PUBLIC_URL,
          Optional.empty(),
          false,
          false,
          Set.of(TunnelAuth.NONE),
          RunnerRequirement.embedded(),
          "scripted failover check");
    }

    @Override
    public synchronized TunnelEndpoint start(int localPort) {
      ProcessRunner started =
          new ProcessRunner(
              new ProcessRunnerConfig(
                  new ArrayList<>(List.of("sh", script.toString())), 0, Duration.ZERO),
              line ->
                  line.strip().startsWith("http://")
                      ? Optional.of(line.strip())
                      : Optional.empty());
      started.start();
      if (!started.awaitReady(Duration.ofSeconds(10))) {
        started.stop();
        throw new TunnelStartupException(id.wireValue() + " script did not print an endpoint");
      }
      runner = started;
      return new TunnelEndpoint(id, started.endpoint().orElseThrow(), Optional.empty());
    }

    @Override
    public synchronized EndpointHealth health() {
      if (runner == null) {
        return EndpointHealth.UNKNOWN;
      }
      return switch (runner.state()) {
        case RUNNING -> EndpointHealth.HEALTHY;
        case FAILED, BINARY_MISSING -> EndpointHealth.UNHEALTHY;
        case STARTING, STOPPED -> EndpointHealth.UNKNOWN;
      };
    }

    @Override
    public synchronized void stop() {
      if (runner == null) {
        return;
      }
      ProcessRunner running = runner;
      runner = null;
      running.stop();
    }
  }
}
