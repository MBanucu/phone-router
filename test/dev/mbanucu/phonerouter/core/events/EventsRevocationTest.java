package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests: gadget revocation closes live event subscriptions and sockets. */
public final class EventsRevocationTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  public static void main(String[] args) throws Exception {
    revocationClosesLiveWebSocketSubscription();
    revocationClosesLiveSseStream();
    System.out.println("PASS EventsRevocationTest");
  }

  private static void revocationClosesLiveWebSocketSubscription() throws Exception {
    try (Fixture fixture = new Fixture()) {
      Socket socket =
          TestWebSocketClient.upgradedSocket(fixture.server, "/_events", fixture.token.token());
      try {
        TestWebSocketClient.sendText(socket, "{\"services\":[\"herdr\"]}");
        assertType("subscribed", readJson(socket.getInputStream()));
        assertType("snapshot", readJson(socket.getInputStream()));

        Response revoked =
            fixture.router.handle(
                new Request("POST", "/_admin/gadgets/laptop-agent/revoke", Map.of(), new byte[0]));
        assertEquals(200, revoked.status());

        socket.setSoTimeout(1000);
        assertConnectionClosed(socket.getInputStream());
      } finally {
        socket.close();
      }
    }
  }

  private static void revocationClosesLiveSseStream() throws Exception {
    try (Fixture fixture = new Fixture()) {
      Response issued =
          fixture.router.handle(
              new Request(
                  "POST",
                  "/_events/ticket",
                  Map.of("Authorization", "Bearer " + fixture.token.token()),
                  new byte[0]));
      assertEquals(200, issued.status());
      String ticket =
          JsonObject.parse(new String(issued.body(), StandardCharsets.UTF_8))
              .requireString("ticket");
      try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), fixture.server.port())) {
        socket.setSoTimeout(3000);
        String request =
            "GET /_events/sse?ticket="
                + ticket
                + "&service=herdr HTTP/1.1\r\nHost: localhost\r\n\r\n";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().flush();
        String head = TestWebSocketClient.readHead(socket.getInputStream());
        assertTrue(head.startsWith("HTTP/1.1 200 OK\r\n"), "SSE status: " + head);
        readSseEvent(socket.getInputStream());

        Response revoked =
            fixture.router.handle(
                new Request("POST", "/_admin/gadgets/laptop-agent/revoke", Map.of(), new byte[0]));
        assertEquals(200, revoked.status());

        socket.setSoTimeout(1000);
        assertConnectionClosed(socket.getInputStream());
      }
    }
  }

  private static void assertConnectionClosed(InputStream in) throws IOException {
    try {
      int b = in.read();
      if (b != -1) {
        throw new AssertionError("expected revoked subscription to close, got byte " + b);
      }
    } catch (java.net.SocketTimeoutException timeout) {
      throw new AssertionError("revoked subscription connection stayed open");
    } catch (IOException reset) {
      // Connection reset also means the live stream terminated.
    }
  }

  private static JsonObject readJson(InputStream in) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(in);
    assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
    return JsonObject.parse(new String(frame.payload(), StandardCharsets.UTF_8));
  }

  private static void assertType(String expected, JsonObject json) {
    assertEquals(expected, json.requireString("type"));
  }

  private static void readSseEvent(InputStream in) throws IOException {
    while (true) {
      String line = readLine(in);
      if (line.isEmpty()) {
        return;
      }
      if (!line.startsWith(":")) {
        continue;
      }
    }
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    while (true) {
      int b = in.read();
      if (b == -1) {
        throw new IOException("stream closed before event end");
      }
      if (b == '\n') {
        break;
      }
      line.write(b);
    }
    String text = line.toString(StandardCharsets.UTF_8);
    return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
  }

  private static final class Fixture implements AutoCloseable {
    final Path directory;
    final SqliteCliDatabase database;
    final GadgetToken token = GadgetToken.generate();
    final RouterHandler router;
    final HttpServer server;

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-events-revocation-test");
      database = new SqliteCliDatabase(directory.resolve("revoke.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      new SqliteGadgetDao(database)
          .create(new Gadget("laptop-agent", Provider.NIXOS, Optional.of(token.tokenHash())));
      new SqliteEndpointDao(database).flip(endpoint("https://herdr.example"));
      router =
          new RouterHandler(
              database,
              new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime),
              token.token()::equals);
      server = new HttpServer(InetAddress.getLoopbackAddress(), 0, router);
      server.start();
    }

    @Override
    public void close() throws IOException {
      server.close();
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(path);
        }
      }
    }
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
        List.of());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
