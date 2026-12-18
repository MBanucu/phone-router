package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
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
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** JVM tests for the read-only SSE events stream behind a short-lived ticket. */
public final class SseEventsTest {
  public static void main(String[] args) throws Exception {
    ticketWithoutBearerIsUnauthorized();
    ticketRejectsNonPost();
    streamWithoutTicketIsUnauthorized();
    unknownTicketIsRejected();
    streamShowsSnapshotThenReplayedEvent();
    streamPushesNewEventAfterConnect();
    ticketIsSingleUse();
    forbiddenServiceIsRejected();
    malformedSubscriptionIsRejected();
    System.out.println("PASS SseEventsTest");
  }

  private static void ticketWithoutBearerIsUnauthorized() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Response response = request(server, "POST", "/_events/ticket", Map.of());

      assertEquals(401, response.status());
    }
  }

  private static void ticketRejectsNonPost() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Response response =
          request(
              server,
              "GET",
              "/_events/ticket",
              Map.of("Authorization", "Bearer " + fixture.laptopToken().token()));

      assertEquals(405, response.status());
      assertEquals("POST", response.headers().get("Allow"));
    }
  }

  private static void streamWithoutTicketIsUnauthorized() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Response response = request(server, "GET", "/_events/sse?service=herdr", Map.of());

      assertEquals(401, response.status());
    }
  }

  private static void unknownTicketIsRejected() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Response response =
          request(server, "GET", "/_events/sse?ticket=unknown&service=herdr", Map.of());

      assertEquals(401, response.status());
    }
  }

  private static void streamShowsSnapshotThenReplayedEvent() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      fixture.flip("herdr", "https://rotated.example");
      String ticket = issueTicket(server, fixture.laptopToken().token());

      try (Socket socket = openStream(server, ticket, "service=herdr&since=herdr:1")) {
        SseEvent snapshot = readEvent(socket.getInputStream());
        assertEquals("snapshot", snapshot.event());
        JsonObject snapshotJson = JsonObject.parse(snapshot.data());
        assertEquals("snapshot", snapshotJson.requireString("type"));
        JsonObject service = snapshotJson.requireObjectList("services").get(0);
        assertEquals("herdr", service.requireString("service"));
        assertEquals(2L, service.requireLong("generation"));
        assertEquals("https://rotated.example", service.requireString("endpoint"));

        SseEvent replayed = readEvent(socket.getInputStream());
        assertEquals("endpoint.changed", replayed.event());
        JsonObject eventJson = JsonObject.parse(replayed.data());
        assertEquals("endpoint.changed", eventJson.requireString("type"));
        assertEquals("herdr", eventJson.requireString("service"));
        assertEquals(2L, eventJson.requireLong("generation"));
        assertEquals("https://rotated.example", eventJson.requireString("endpoint"));
        assertTrue(eventJson.requireLong("seq") > 0L, "replayed event needs a seq");
        assertEquals(Long.toString(eventJson.requireLong("seq")), replayed.id());
      }
    }
  }

  private static void streamPushesNewEventAfterConnect() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      String ticket = issueTicket(server, fixture.laptopToken().token());

      try (Socket socket = openStream(server, ticket, "service=herdr")) {
        SseEvent snapshot = readEvent(socket.getInputStream());
        assertEquals("snapshot", snapshot.event());
        JsonObject service = JsonObject.parse(snapshot.data()).requireObjectList("services").get(0);
        assertEquals(1L, service.requireLong("generation"));

        fixture.flip("herdr", "https://later.example");

        SseEvent pushed = readEvent(socket.getInputStream());
        assertEquals("endpoint.changed", pushed.event());
        JsonObject eventJson = JsonObject.parse(pushed.data());
        assertEquals("herdr", eventJson.requireString("service"));
        assertEquals(2L, eventJson.requireLong("generation"));
        assertEquals("https://later.example", eventJson.requireString("endpoint"));
      }
    }
  }

  private static void ticketIsSingleUse() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      String ticket = issueTicket(server, fixture.laptopToken().token());

      try (Socket socket = openStream(server, ticket, "service=herdr")) {
        assertEquals("snapshot", readEvent(socket.getInputStream()).event());
      }
      Response reused = request(server, "GET", streamTarget(ticket, "service=herdr"), Map.of());

      assertEquals(401, reused.status());
    }
  }

  private static void forbiddenServiceIsRejected() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      String ticket = issueTicket(server, fixture.laptopToken().token());

      Response response = request(server, "GET", streamTarget(ticket, "service=notes"), Map.of());

      assertEquals(403, response.status());
    }
  }

  private static void malformedSubscriptionIsRejected() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      String ticket = issueTicket(server, fixture.laptopToken().token());

      Response missingService = request(server, "GET", streamTarget(ticket, ""), Map.of());
      Response badSince =
          request(server, "GET", streamTarget(ticket, "service=herdr&since=herdr:one"), Map.of());

      assertEquals(400, missingService.status());
      assertEquals(400, badSince.status());
    }
  }

  private static String issueTicket(HttpServer server, String token) throws Exception {
    Response response =
        request(server, "POST", "/_events/ticket", Map.of("Authorization", "Bearer " + token));

    assertEquals(200, response.status());
    JsonObject body = JsonObject.parse(response.body());
    String ticket = body.requireString("ticket");
    assertTrue(!ticket.isBlank(), "ticket must not be blank");
    assertTrue(body.requireLong("expiresAt") > 0L, "ticket needs an expiry");
    return ticket;
  }

  private static String streamTarget(String ticket, String query) {
    String base = "/_events/sse?ticket=" + ticket;
    return query.isEmpty() ? base : base + "&" + query;
  }

  private static Socket openStream(HttpServer server, String ticket, String query)
      throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
    socket.setSoTimeout(3000);
    String request =
        "GET "
            + streamTarget(ticket, query)
            + " HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n\r\n";
    send(socket, request.getBytes(StandardCharsets.ISO_8859_1));
    String head = readHead(socket.getInputStream());
    assertTrue(head.startsWith("HTTP/1.1 200 OK\r\n"), "SSE status: " + head);
    assertTrue(
        headers(head).get("Content-Type").startsWith("text/event-stream"),
        "SSE content type: " + head);
    return socket;
  }

  private static Response request(
      HttpServer server, String method, String target, Map<String, String> headers)
      throws IOException {
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
      socket.setSoTimeout(3000);
      StringBuilder request = new StringBuilder();
      request.append(method).append(' ').append(target).append(" HTTP/1.1\r\n");
      request.append("Host: localhost\r\n");
      for (Map.Entry<String, String> header : headers.entrySet()) {
        request.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
      }
      request.append("\r\n");
      send(socket, request.toString().getBytes(StandardCharsets.ISO_8859_1));
      String head = readHead(socket.getInputStream());
      String[] statusLine = head.substring(0, head.indexOf("\r\n")).split(" ");
      int status = Integer.parseInt(statusLine[1]);
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int read;
      while ((read = socket.getInputStream().read(buffer)) != -1) {
        body.write(buffer, 0, read);
      }
      return new Response(status, headers(head), body.toString(StandardCharsets.UTF_8));
    }
  }

  private static SseEvent readEvent(InputStream in) throws IOException {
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
        throw new AssertionError("stream closed before an event arrived");
      }
      if (b == '\n') {
        break;
      }
      line.write(b);
    }
    String text = line.toString(StandardCharsets.UTF_8);
    return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
  }

  private static String readHead(InputStream in) throws IOException {
    byte[] terminator = {'\r', '\n', '\r', '\n'};
    ByteArrayOutputStream head = new ByteArrayOutputStream();
    int matched = 0;
    while (matched < terminator.length) {
      int b = in.read();
      if (b == -1) {
        throw new AssertionError(
            "connection closed before header end: " + head.toString(StandardCharsets.ISO_8859_1));
      }
      head.write(b);
      if (b == terminator[matched]) {
        matched++;
      } else {
        matched = b == terminator[0] ? 1 : 0;
      }
    }
    return head.toString(StandardCharsets.ISO_8859_1);
  }

  private static Map<String, String> headers(String head) {
    Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    String[] lines = head.split("\r\n");
    for (int i = 1; i < lines.length; i++) {
      if (lines[i].isEmpty()) {
        continue;
      }
      int colon = lines[i].indexOf(':');
      if (colon < 0) {
        throw new AssertionError("bad header line: " + lines[i]);
      }
      headers.put(lines[i].substring(0, colon).trim(), lines[i].substring(colon + 1).trim());
    }
    return headers;
  }

  private static void send(Socket socket, byte[] bytes) throws IOException {
    OutputStream out = socket.getOutputStream();
    out.write(bytes);
    out.flush();
  }

  private record SseEvent(String id, String event, String data) {}

  private record Response(int status, Map<String, String> headers, String body) {}

  private static final class Fixture implements AutoCloseable {
    private final Path directory;
    private final GadgetToken laptopToken = GadgetToken.generate();
    private final GadgetToken phoneToken = GadgetToken.generate();
    private final SqliteCliDatabase database;
    private final SqliteEndpointDao endpoints;
    private final HttpServer.Handler handler;

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-sse-test");
      database = new SqliteCliDatabase(directory.resolve("events.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
      gadgets.create(
          new Gadget("laptop-agent", Provider.NIXOS, Optional.of(laptopToken.tokenHash())));
      gadgets.create(
          new Gadget("phone-agent", Provider.TERMUX, Optional.of(phoneToken.tokenHash())));
      Set<String> acceptedTokens = Set.of(laptopToken.token(), phoneToken.token());
      TokenVerifier verifier = acceptedTokens::contains;
      EventHub hub = new EventHub();
      endpoints = new SqliteEndpointDao(database, hub);
      endpoints.flip(endpoint("herdr", "laptop-agent", "https://initial.example"));
      endpoints.flip(endpoint("notes", "phone-agent", "https://notes.example"));
      RouterHandler router =
          new RouterHandler(
              database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier, hub);
      this.handler = new TokenAuth(router, verifier);
    }

    GadgetToken laptopToken() {
      return laptopToken;
    }

    void flip(String service, String address) {
      endpoints.flip(endpoint(service, "laptop-agent", address));
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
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

  private static Endpoint endpoint(String service, String address) {
    return endpoint(service, "laptop-agent", address);
  }

  private static Endpoint endpoint(String service, String gadget, String address) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        1_700_000_000_000L,
        1_700_000_300_000L,
        EndpointHealth.HEALTHY,
        1_700_000_100_000L,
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
