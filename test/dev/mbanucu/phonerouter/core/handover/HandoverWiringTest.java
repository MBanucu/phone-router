package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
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
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM test: two /_events subscribers ACK a handover and get the retirement event. */
public final class HandoverWiringTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  public static void main(String[] args) throws Exception {
    twoSubscribersAcknowledgeOverWebSocketAndRetire();
    System.out.println("PASS HandoverWiringTest");
  }

  private static void twoSubscribersAcknowledgeOverWebSocketAndRetire() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket first =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token().token());
      Socket second =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token().token());
      try {
        subscribe(first, "herdr");
        subscribe(second, "herdr");

        long now = System.currentTimeMillis();
        HandoverStarted started =
            fixture
                .router()
                .handovers()
                .start(
                    new HandoverRequest(
                        "herdr",
                        endpoint("https://herdr-rotated.example"),
                        HandoverReason.ROTATION,
                        HandoverMode.ACK_BARRIER,
                        now + 5_000L,
                        0L),
                    now);

        for (Socket socket : List.of(first, second)) {
          String text = readText(socket);
          JsonObject changed = JsonObject.parse(text);
          assertEquals("endpoint.changed", changed.requireString("type"));
          assertEquals("herdr", changed.requireString("service"));
          assertEquals(2L, changed.requireLong("generation"));
          assertEquals("https://herdr-rotated.example", changed.requireString("endpoint"));
          assertEquals("rotation", changed.requireString("reason"));
          assertEquals(started.handoverId(), changed.requireString("handoverId"));
          assertEquals(true, text.contains("\"ackRequired\":true"));
        }

        String ack = new EndpointAck(started.handoverId(), "herdr", 0).toJson();
        TestWebSocketClient.sendText(first, ack);
        TestWebSocketClient.sendText(second, ack);

        for (Socket socket : List.of(first, second)) {
          JsonObject retired = readJson(socket);
          assertEquals("endpoint.retired", retired.requireString("type"));
          assertEquals("herdr", retired.requireString("service"));
          assertEquals(1L, retired.requireLong("generation"));
          assertEquals("https://herdr.example", retired.requireString("endpoint"));
          assertEquals("rotation", retired.requireString("reason"));
          assertEquals(started.handoverId(), retired.requireString("handoverId"));
        }

        Endpoint current = fixture.endpoints().findByService("herdr").orElseThrow();
        assertEquals(2L, current.generation());
        assertEquals(Optional.empty(), current.fallback());
        TestWebSocketClient.sendClose(first);
        assertEquals(
            TestWebSocketClient.OPCODE_CLOSE,
            TestWebSocketClient.readFrame(first.getInputStream()).opcode());
        TestWebSocketClient.sendClose(second);
        assertEquals(
            TestWebSocketClient.OPCODE_CLOSE,
            TestWebSocketClient.readFrame(second.getInputStream()).opcode());
      } finally {
        first.close();
        second.close();
      }
    }
  }

  private static void subscribe(Socket socket, String service) throws IOException {
    TestWebSocketClient.sendText(socket, "{\"services\":[\"" + service + "\"]}");
    assertEquals("subscribed", readJson(socket).requireString("type"));
    assertEquals("snapshot", readJson(socket).requireString("type"));
  }

  private static JsonObject readJson(Socket socket) throws IOException {
    return JsonObject.parse(readText(socket));
  }

  private static String readText(Socket socket) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
    assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
    return new String(frame.payload(), StandardCharsets.UTF_8);
  }

  private static final class Fixture implements AutoCloseable {
    private final Path directory;
    private final SqliteCliDatabase database;
    private final GadgetToken token = GadgetToken.generate();
    private final EventHub hub = new EventHub();
    private final SqliteEndpointDao endpoints;
    private final RouterHandler router;

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-handover-wiring-test");
      database = new SqliteCliDatabase(directory.resolve("handover.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
      gadgets.create(new Gadget("laptop-agent", Provider.NIXOS, Optional.of(token.tokenHash())));
      endpoints = new SqliteEndpointDao(database);
      endpoints.flip(endpoint("https://herdr.example"));
      TokenVerifier verifier = token.token()::equals;
      router =
          new RouterHandler(
              database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier, hub);
    }

    GadgetToken token() {
      return token;
    }

    RouterHandler router() {
      return router;
    }

    SqliteEndpointDao endpoints() {
      return endpoints;
    }

    HttpServer server() throws IOException {
      HttpServer server =
          new HttpServer(
              InetAddress.getLoopbackAddress(), 0, new TokenAuth(router, token.token()::equals));
      server.start();
      return server;
    }

    @Override
    public void close() throws IOException {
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
}
