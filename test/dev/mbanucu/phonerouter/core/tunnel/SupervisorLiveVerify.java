package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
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
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Live check: configures a phone-managed service through the admin API, starts a real cloudflared
 * tunnel through the supervisor, resolves the registered endpoint and fetches a dummy local service
 * through it.
 */
public final class SupervisorLiveVerify {
  private static final String TOKEN = "verify-supervisor-token";
  private static final String SERVICE = "live-dummy";
  private static final String BODY = "supervisor-dummy-ok";
  private static final long FETCH_TIMEOUT_MILLIS = 40_000L;
  private static final long RETRY_DELAY_MILLIS = 500L;
  private static final String DOH_URL = "https://cloudflare-dns.com/dns-query";

  public static void main(String[] args) throws Exception {
    try (ServerSocket dummy = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
      Thread server = new Thread(() -> serve(dummy), "dummy-http");
      server.setDaemon(true);
      server.start();
      int dummyPort = dummy.getLocalPort();
      System.out.println("DUMMY http://127.0.0.1:" + dummyPort);
      verify(dummyPort);
    }
  }

  private static void verify(int dummyPort) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-supervisor-verify");
    SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("verify.db"));
    try {
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      TunnelProviderRegistry registry = new TunnelProviderRegistry();
      registry.register(new CloudflaredRunner());
      TokenVerifier verifier = TOKEN::equals;
      RouterHandler router = new RouterHandler(database, verifier, registry);
      HttpServer server =
          new HttpServer(InetAddress.getLoopbackAddress(), 0, new TokenAuth(router, verifier));
      server.start();
      try {
        verifyThroughServer(server.port(), dummyPort);
      } finally {
        router.tunnels().stopAll();
        server.close();
      }
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void verifyThroughServer(int port, int dummyPort) throws Exception {
    ManagedService config =
        new ManagedService(
            SERVICE,
            dummyPort,
            new ProviderStrategy(
                List.of(TunnelProvider.CLOUDFLARE_QUICK),
                new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));

    LocalResponse created = request(port, "POST", "/_admin/services", config.toJson());
    System.out.println("CREATE " + created.status() + " " + created.body());
    require(created.status() == 201, "expected 201 from admin config, got " + created.status());

    LocalResponse resolved = request(port, "GET", "/_resolve/" + SERVICE, null);
    System.out.println("RESOLVE " + resolved.status() + " " + resolved.body());
    require(resolved.status() == 200, "expected 200 from resolve, got " + resolved.status());
    JsonObject lookup = JsonObject.parse(resolved.body());
    String address = lookup.requireString("endpoint");
    System.out.println("ENDPOINT " + address + " PROVIDER " + lookup.requireString("provider"));
    require(
        "cloudflare-quick".equals(lookup.requireString("provider")),
        "expected cloudflare-quick provider");

    String body = fetchWithRetry(address);
    System.out.println("BODY " + body);
    require(body.contains(BODY), "unexpected body through tunnel: " + body);

    LocalResponse deleted = request(port, "DELETE", "/_admin/services/" + SERVICE, null);
    System.out.println("DELETE " + deleted.status());
    require(deleted.status() == 204, "expected 204 from delete, got " + deleted.status());

    LocalResponse after = request(port, "GET", "/_resolve/" + SERVICE, null);
    System.out.println("RESOLVE_AFTER_DELETE " + after.status());
    require(after.status() == 404, "expected 404 after delete, got " + after.status());
    System.out.println("LIVE VERIFY OK");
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

  private static String fetchWithRetry(String address) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FETCH_TIMEOUT_MILLIS);
    IOException last = null;
    int attempt = 0;
    while (System.nanoTime() < deadline) {
      attempt++;
      try {
        String body = fetch(address);
        if (body.contains(BODY)) {
          return body;
        }
        last = new IOException("unexpected body: " + body);
      } catch (IOException error) {
        last = error;
      }
      System.out.println("attempt " + attempt + " pending: " + last.getMessage());
      if (System.nanoTime() >= deadline) {
        break;
      }
      Thread.sleep(RETRY_DELAY_MILLIS);
    }
    throw last != null ? last : new IOException("no response from " + address);
  }

  private static String fetch(String address) throws IOException {
    // A fresh trycloudflare.com name can miss the phone's local resolver; ask Cloudflare DoH.
    ProcessBuilder builder =
        new ProcessBuilder("curl", "-fsS", "-m", "10", "--doh-url", DOH_URL, address);
    builder.redirectErrorStream(true);
    Process curl = builder.start();
    String text = new String(curl.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
    try {
      int exit = curl.waitFor();
      if (exit != 0) {
        throw new IOException("curl exit " + exit + ": " + text);
      }
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted waiting for curl", error);
    }
    return text;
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
}
