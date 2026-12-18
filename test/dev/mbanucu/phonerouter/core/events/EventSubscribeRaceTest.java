package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.handover.HandoverCoordinator;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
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
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** JVM tests: an event committed during subscribe/replay is not lost (WebSocket and SSE). */
public final class EventSubscribeRaceTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  public static void main(String[] args) throws Exception {
    flipDuringWebSocketSubscribeIsDelivered();
    flipDuringSseSubscribeIsDelivered();
    System.out.println("PASS EventSubscribeRaceTest");
  }

  private static void flipDuringWebSocketSubscribeIsDelivered() throws Exception {
    try (Fixture fixture = new Fixture()) {
      EventsEndpoint endpoint =
          new EventsEndpoint(
              token -> Set.of("herdr"),
              fixture.endpoints,
              fixture.racingReplay,
              fixture.hub,
              fixture.handover);
      try (HttpServer server = server(endpoint);
          Socket socket = TestWebSocketClient.upgradedSocket(server, "/_events", "gadget-token")) {
        TestWebSocketClient.sendText(socket, "{\"services\":[\"herdr\"]}");
        assertType("subscribed", readJson(socket.getInputStream()));
        assertType("snapshot", readJson(socket.getInputStream()));
        JsonObject event = readJson(socket.getInputStream());

        assertEquals("endpoint.changed", event.requireString("type"));
        assertEquals("herdr", event.requireString("service"));
        assertEquals(2L, event.requireLong("generation"));
        assertEquals("https://during.example", event.requireString("endpoint"));
      }
    }
  }

  private static void flipDuringSseSubscribeIsDelivered() throws Exception {
    try (Fixture fixture = new Fixture()) {
      SseTicketStore tickets = new SseTicketStore();
      SseEndpoint endpoint =
          new SseEndpoint(
              token -> Set.of("herdr"),
              fixture.endpoints,
              fixture.racingReplay,
              fixture.hub,
              tickets);
      String ticket = tickets.issue("gadget-token").ticket();
      try (HttpServer server = server(endpoint);
          Socket socket = openSse(server, "/_events/sse?ticket=" + ticket + "&service=herdr")) {
        SseEvent snapshot = readSseEvent(socket.getInputStream());
        assertEquals("snapshot", snapshot.event());
        SseEvent live = readSseEvent(socket.getInputStream());
        assertEquals("endpoint.changed", live.event());
        JsonObject event = JsonObject.parse(live.data());
        assertEquals(2L, event.requireLong("generation"));
        assertEquals("https://during.example", event.requireString("endpoint"));
      }
    }
  }

  private static byte[] maskedText(String text) {
    byte[] payload = text.getBytes(StandardCharsets.UTF_8);
    byte[] mask = {0x12, 0x34, 0x56, 0x78};
    ByteArrayOutputStream frame = new ByteArrayOutputStream();
    frame.write(0x81);
    frame.write(0x80 | payload.length);
    frame.writeBytes(mask);
    for (int i = 0; i < payload.length; i++) {
      frame.write(payload[i] ^ mask[i % mask.length]);
    }
    return frame.toByteArray();
  }

  private static HttpServer server(HttpServer.Handler handler) throws IOException {
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
    server.start();
    return server;
  }

  private static Socket openSse(HttpServer server, String target) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
    socket.setSoTimeout(3000);
    String request = "GET " + target + " HTTP/1.1\r\nHost: localhost\r\n\r\n";
    socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
    socket.getOutputStream().flush();
    String head = TestWebSocketClient.readHead(socket.getInputStream());
    if (!head.startsWith("HTTP/1.1 200 OK\r\n")) {
      throw new AssertionError("SSE status: " + head);
    }
    return socket;
  }

  private static JsonObject readJson(InputStream in) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(in);
    assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
    return JsonObject.parse(new String(frame.payload(), StandardCharsets.UTF_8));
  }

  private record SseEvent(String id, String event, String data) {}

  private static SseEvent readSseEvent(InputStream in) throws IOException {
    String id = "";
    String event = "";
    StringBuilder data = new StringBuilder();
    while (true) {
      String line = readLine(in);
      if (line.isEmpty()) {
        if (event.isEmpty() && data.length() == 0) {
          continue;
        }
        return new SseEvent(id, event, data.toString());
      }
      if (line.startsWith(":")) {
        continue;
      }
      int colon = line.indexOf(':');
      String field = colon < 0 ? line : line.substring(0, colon);
      String value = colon < 0 ? "" : line.substring(colon + 1);
      if (value.startsWith(" ")) {
        value = value.substring(1);
      }
      switch (field) {
        case "id":
          id = value;
          break;
        case "event":
          event = value;
          break;
        case "data":
          if (data.length() > 0) {
            data.append('\n');
          }
          data.append(value);
          break;
        default:
          break;
      }
    }
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    while (true) {
      int b = in.read();
      if (b == -1) {
        throw new AssertionError("stream closed before an SSE event arrived");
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
    final SqliteEndpointDao endpoints;
    final SqliteEventLog eventLog;
    final EventHub hub = new EventHub();
    final HandoverCoordinator handover;
    final EventReplay racingReplay;
    private final AtomicBoolean raced = new AtomicBoolean();

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-subscribe-race-test");
      database = new SqliteCliDatabase(directory.resolve("race.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      endpoints = new SqliteEndpointDao(database, hub);
      endpoints.flip(endpoint("https://initial.example"));
      eventLog = new SqliteEventLog(database);
      handover = new HandoverCoordinator(endpoints, eventLog, hub);
      racingReplay =
          (services, since) -> {
            ReplayResult result = eventLog.replay(services, since);
            if (raced.compareAndSet(false, true)) {
              endpoints.flip(endpoint("https://during.example"));
            }
            return result;
          };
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

  private static void assertType(String expected, JsonObject json) {
    assertEquals(expected, json.requireString("type"));
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
