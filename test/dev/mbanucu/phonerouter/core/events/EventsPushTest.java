package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.json.JsonObject;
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
import dev.mbanucu.phonerouter.core.registry.StaleGenerationException;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for pushing endpoint.changed events on flip to /_events subscribers. */
public final class EventsPushTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  private static String herdrChangedJson(long seq) {
    return "{\"type\":\"endpoint.changed\",\"service\":\"herdr\",\"generation\":2,"
        + "\"endpoint\":\"https://herdr-rotated.example\",\"provider\":\"cloudflare-quick\","
        + "\"issuedAt\":1700000000000,\"expiresAt\":1700000300000,\"health\":\"healthy\","
        + "\"candidates\":[{\"kind\":\"tunnel\",\"address\":\"https://tunnel.example\","
        + "\"ttl\":60,\"expiresAt\":1700000300000}],\"seq\":"
        + seq
        + "}";
  }

  public static void main(String[] args) throws Exception {
    flipPushesEndpointChangedToSubscriber();
    flipDoesNotPushToSubscribersOfOtherServices();
    flipPushesToEverySubscriberOfService();
    deadSubscriberDoesNotBreakPush();
    flipNotifiesPublisherWithLoggedEvent();
    System.out.println("PASS EventsPushTest");
  }

  private static void flipPushesEndpointChangedToSubscriber() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token().token());
      try {
        subscribe(socket, "herdr");
        fixture.flip("herdr", "https://herdr-rotated.example");
        Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());

        assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
        assertEquals(herdrChangedJson(2), new String(frame.payload(), StandardCharsets.UTF_8));
        sendCloseAndExpectClose(socket);
      } finally {
        socket.close();
      }
    }
  }

  private static void flipDoesNotPushToSubscribersOfOtherServices() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token().token());
      try {
        subscribe(socket, "herdr");
        fixture.flip("notes", "https://notes-rotated.example");
        fixture.flip("herdr", "https://herdr-rotated.example");
        Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());

        assertEquals(herdrChangedJson(3), new String(frame.payload(), StandardCharsets.UTF_8));
        sendCloseAndExpectClose(socket);
      } finally {
        socket.close();
      }
    }
  }

  private static void flipPushesToEverySubscriberOfService() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket first =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token().token());
      Socket second =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token().token());
      try {
        subscribe(first, "herdr");
        subscribe(second, "herdr");
        fixture.flip("herdr", "https://herdr-rotated.example");

        for (Socket socket : List.of(first, second)) {
          Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
          assertEquals(herdrChangedJson(2), new String(frame.payload(), StandardCharsets.UTF_8));
        }
        sendCloseAndExpectClose(first);
        sendCloseAndExpectClose(second);
      } finally {
        first.close();
        second.close();
      }
    }
  }

  private static void deadSubscriberDoesNotBreakPush() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket live = TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token().token());
      Socket dead = TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token().token());
      try {
        subscribe(live, "herdr");
        subscribe(dead, "herdr");
        dead.close();
        fixture.flip("herdr", "https://herdr-rotated.example");
        Frame frame = TestWebSocketClient.readFrame(live.getInputStream());

        assertEquals(herdrChangedJson(2), new String(frame.payload(), StandardCharsets.UTF_8));
        sendCloseAndExpectClose(live);
      } finally {
        live.close();
      }
    }
  }

  private static void flipNotifiesPublisherWithLoggedEvent() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-flip-listener-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("flip.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      List<EndpointEvent> published = new ArrayList<>();
      SqliteEndpointDao endpoints = new SqliteEndpointDao(database, published::add);

      Endpoint stored = endpoints.flip(endpoint("herdr", "https://one.example"));
      assertEquals(1, published.size());
      assertEquals(1L, published.get(0).seq());
      assertEquals("endpoint.changed", published.get(0).type());
      assertEquals(stored, published.get(0).endpoint());
      assertEquals(1L, stored.generation());

      endpoints.flip(endpoint("herdr", "https://two.example"));
      assertEquals(2, published.size());
      assertEquals(2L, published.get(1).seq());
      assertEquals(2L, published.get(1).generation());

      assertThrows(
          StaleGenerationException.class,
          () -> endpoints.flip(endpoint("herdr", "https://stale.example")));
      assertEquals(2, published.size());
    } finally {
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(path);
        }
      }
    }
  }

  private static void subscribe(Socket socket, String service) throws IOException {
    TestWebSocketClient.sendText(socket, "{\"services\":[\"" + service + "\"]}");
    Frame ackFrame = TestWebSocketClient.readFrame(socket.getInputStream());
    JsonObject ack = JsonObject.parse(new String(ackFrame.payload(), StandardCharsets.UTF_8));
    assertEquals("subscribed", ack.requireString("type"));
    assertEquals(List.of(service), ack.optionalStringList("services"));
    Frame snapshotFrame = TestWebSocketClient.readFrame(socket.getInputStream());
    JsonObject snapshot =
        JsonObject.parse(new String(snapshotFrame.payload(), StandardCharsets.UTF_8));
    assertEquals("snapshot", snapshot.requireString("type"));
  }

  private static void sendCloseAndExpectClose(Socket socket) throws IOException {
    TestWebSocketClient.sendClose(socket);
    Frame close = TestWebSocketClient.readFrame(socket.getInputStream());
    assertEquals(TestWebSocketClient.OPCODE_CLOSE, close.opcode());
    assertEquals(1000, TestWebSocketClient.closeStatus(close));
  }

  private static final class Fixture implements AutoCloseable {
    private final Path directory;
    private final GadgetToken token = GadgetToken.generate();
    private final SqliteEndpointDao endpoints;
    private final HttpServer.Handler handler;

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-events-push-test");
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("events.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
      gadgets.create(new Gadget("laptop-agent", Provider.NIXOS, Optional.of(token.tokenHash())));
      EventHub hub = new EventHub();
      endpoints = new SqliteEndpointDao(database, hub);
      endpoints.flip(endpoint("herdr", "https://herdr.example"));
      TokenVerifier verifier = token.token()::equals;
      RouterHandler router =
          new RouterHandler(
              database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier, hub);
      handler = new TokenAuth(router, verifier);
    }

    GadgetToken token() {
      return token;
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(java.net.InetAddress.getLoopbackAddress(), 0, handler);
      server.start();
      return server;
    }

    void flip(String service, String address) {
      endpoints.flip(endpoint(service, address));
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

  private static Endpoint endpoint(String service, String address) {
    return new Endpoint(
        service,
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

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
