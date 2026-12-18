package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.handover.SubscriberKind;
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
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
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
import java.util.Set;

/** JVM tests for the EventTransport SPI, built-in plugins, registry and strategy selection. */
public final class EventTransportTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-event-transport-test");
    try {
      registryListsFourBuiltInTransportsAndCapabilityTable();
      registryRejectsInvalidAndDuplicateTransports();
      strategyDefaultsToFallbackOrderAndRoundTripsJson();
      strategyRejectsEmptyDuplicateAndUnknownTransports();
      selectorFallsBackAndSkipsUnavailableOrRejectingTransports();
      builtInCapabilitiesMapReceiptsToSubscriberKind();
      subscribeMessageParsesOptionalTransportStrategy();
      wssSubscribeSelectsConfiguredTransportWithFallbackAndFailsClosed(directory.resolve("wss.db"));
      sseStreamUsesConfiguredTransportSelectionFailClosed(directory.resolve("sse.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS EventTransportTest");
  }

  private static void registryListsFourBuiltInTransportsAndCapabilityTable() {
    EventTransportRegistry registry = BuiltInEventTransports.registry();

    assertEquals(
        List.of(
            EventTransportKind.PULL,
            EventTransportKind.SSE,
            EventTransportKind.WEBHOOK,
            EventTransportKind.WSS),
        registry.transports().stream().map(EventTransport::kind).toList());
    assertEquals(
        Optional.of(registry.require(EventTransportKind.WSS)),
        registry.find(EventTransportKind.WSS));
    assertContains(
        assertThrows(
                IllegalArgumentException.class,
                () -> BuiltInEventTransports.registry().require(null))
            .getMessage(),
        "kind");

    String expected =
        String.join(
            "\n",
            "| Transport | Push | Receipts | ACK | Description |",
            "| --- | --- | --- | --- | --- |",
            "| pull | no | no | no | on-demand pull via /_resolve and replay cursor |",
            "| sse | yes | no | no | read-only SSE /_events/sse stream behind short-lived ticket |",
            "| webhook | yes | yes | no | HMAC-signed webhook POST with 2xx receipts and"
                + " public-only payload |",
            "| wss | yes | yes | yes | WebSocket /_events live push with endpoint.ack receipts |");
    assertEquals(expected, registry.capabilityTable());
  }

  private static void registryRejectsInvalidAndDuplicateTransports() {
    EventTransportRegistry registry = new EventTransportRegistry();
    FakeTransport wss = new FakeTransport(EventTransportKind.WSS, wssCapabilities());
    registry.register(wss);

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () -> registry.register(new FakeTransport(EventTransportKind.WSS, wssCapabilities())));
    assertContains(duplicate.getMessage(), "already registered");

    assertThrows(IllegalArgumentException.class, () -> registry.register(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeTransport(null, wssCapabilities())));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeTransport(EventTransportKind.SSE, null)));
    assertThrows(IllegalArgumentException.class, () -> registry.find(null));
    assertEquals(Optional.empty(), registry.find(EventTransportKind.PULL));
  }

  private static void strategyDefaultsToFallbackOrderAndRoundTripsJson() {
    EventTransportStrategy defaults = EventTransportStrategy.defaults();

    assertEquals(
        List.of(
            EventTransportKind.WSS,
            EventTransportKind.SSE,
            EventTransportKind.WEBHOOK,
            EventTransportKind.PULL),
        defaults.transports());
    assertEquals("{\"transports\":[\"wss\",\"sse\",\"webhook\",\"pull\"]}", defaults.toJson());
    assertEquals(defaults, EventTransportStrategy.fromJson(defaults.toJson()));

    EventTransportStrategy configured =
        EventTransportStrategy.fromJson("{\"transports\":[\"sse\",\"pull\"]}");
    assertEquals(List.of(EventTransportKind.SSE, EventTransportKind.PULL), configured.transports());
    assertEquals("{\"transports\":[\"sse\",\"pull\"]}", configured.toJson());
    assertEquals(
        List.of(EventTransportKind.WEBHOOK, EventTransportKind.SSE),
        EventTransportStrategy.fromWireValues(List.of("webhook", "sse")).transports());
  }

  private static void strategyRejectsEmptyDuplicateAndUnknownTransports() {
    IllegalArgumentException empty =
        assertThrows(IllegalArgumentException.class, () -> new EventTransportStrategy(List.of()));
    assertContains(empty.getMessage(), "transports");

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new EventTransportStrategy(
                    List.of(EventTransportKind.SSE, EventTransportKind.SSE)));
    assertContains(duplicate.getMessage(), "duplicate");

    assertThrows(
        IllegalArgumentException.class,
        () -> EventTransportStrategy.fromJson("{\"transports\":[\"bogus\"]}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> EventTransportStrategy.fromJson("{\"transports\":[]}"));
    assertThrows(IllegalArgumentException.class, () -> EventTransportStrategy.fromWireValues(null));
    assertThrows(IllegalArgumentException.class, () -> EventTransportKind.fromWire(null));
    assertThrows(
        IllegalArgumentException.class, () -> EventTransportKind.fromWire("carrier-pigeon"));

    assertThrows(
        IllegalArgumentException.class,
        () -> new EventTransportCapabilities(true, false, true, "ack without receipts"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new EventTransportCapabilities(true, true, true, " "));
  }

  private static void selectorFallsBackAndSkipsUnavailableOrRejectingTransports() {
    EventTransportRegistry registry = BuiltInEventTransports.registry();
    EventTransportSelector selector = new EventTransportSelector(registry);

    EventTransportSelection fallback =
        selector.select(
            EventTransportStrategy.defaults(),
            EventTransportRequest.standard(),
            Set.of(EventTransportKind.WSS, EventTransportKind.WEBHOOK));
    assertEquals(Optional.of(EventTransportKind.WSS), fallback.chosen().map(EventTransport::kind));
    assertEquals("selected wss; skipped sse (unavailable), pull (unavailable)", fallback.reason());

    EventTransportSelection receipts =
        selector.select(
            new EventTransportStrategy(
                List.of(
                    EventTransportKind.SSE, EventTransportKind.PULL, EventTransportKind.WEBHOOK)),
            EventTransportRequest.requiringReceipts());
    assertEquals(
        Optional.of(EventTransportKind.WEBHOOK), receipts.chosen().map(EventTransport::kind));
    assertEquals(
        "selected webhook; skipped sse (no delivery receipts), pull (no delivery receipts)",
        receipts.reason());

    EventTransportSelection unavailable =
        selector.select(
            new EventTransportStrategy(List.of(EventTransportKind.WSS)),
            EventTransportRequest.standard(),
            Set.of());
    assertTrue(unavailable.chosen().isEmpty(), "no transport is available");
    assertEquals("no viable transport; skipped wss (unavailable)", unavailable.reason());

    EventTransportSelection missing =
        new EventTransportSelector(new EventTransportRegistry())
            .select(EventTransportStrategy.defaults(), EventTransportRequest.standard());
    assertTrue(missing.chosen().isEmpty(), "empty registry has no viable transport");
    assertContains(missing.reason(), "wss (not registered)");

    EventTransportRegistry throwingRegistry = new EventTransportRegistry();
    throwingRegistry.register(
        new FakeTransport(EventTransportKind.PULL, pullCapabilities()) {
          @Override
          public Optional<String> rejection(EventTransportRequest request) {
            throw new IllegalStateException("boom");
          }
        });
    EventTransportSelection broken =
        new EventTransportSelector(throwingRegistry)
            .select(
                new EventTransportStrategy(List.of(EventTransportKind.PULL)),
                EventTransportRequest.standard());
    assertTrue(broken.chosen().isEmpty(), "throwing plugin must fail closed");
    assertEquals("no viable transport; skipped pull (rejection error: boom)", broken.reason());

    assertThrows(IllegalArgumentException.class, () -> new EventTransportSelector(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> selector.select(null, EventTransportRequest.standard()));
    assertThrows(
        IllegalArgumentException.class,
        () -> selector.select(EventTransportStrategy.defaults(), null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            selector.select(
                EventTransportStrategy.defaults(), EventTransportRequest.standard(), null));
  }

  private static void builtInCapabilitiesMapReceiptsToSubscriberKind() {
    EventTransportRegistry registry = BuiltInEventTransports.registry();

    EventTransportCapabilities wss = registry.require(EventTransportKind.WSS).capabilities();
    assertTrue(wss.push(), "wss pushes");
    assertTrue(wss.deliveryReceipts(), "wss receipts");
    assertTrue(wss.ackCapable(), "wss acks");
    assertEquals(SubscriberKind.ACK_CAPABLE, wss.subscriberKind());

    EventTransportCapabilities sse = registry.require(EventTransportKind.SSE).capabilities();
    assertTrue(sse.push(), "sse pushes");
    assertTrue(!sse.deliveryReceipts(), "sse has no receipts");
    assertEquals(SubscriberKind.PULL_ONLY, sse.subscriberKind());

    EventTransportCapabilities webhook =
        registry.require(EventTransportKind.WEBHOOK).capabilities();
    assertTrue(webhook.deliveryReceipts(), "webhook receives 2xx receipts");
    assertTrue(!webhook.ackCapable(), "webhook stays out of the required ACK set");
    assertEquals(SubscriberKind.PULL_ONLY, webhook.subscriberKind());

    EventTransportCapabilities pull = registry.require(EventTransportKind.PULL).capabilities();
    assertTrue(!pull.push(), "pull is client-driven");
    assertTrue(!pull.deliveryReceipts(), "pull has no receipts");
    assertEquals(SubscriberKind.PULL_ONLY, pull.subscriberKind());
  }

  private static void subscribeMessageParsesOptionalTransportStrategy() {
    SubscribeMessage defaulted =
        SubscribeMessage.fromJson("{\"services\":[\"herdr\"],\"since\":{\"herdr\":1}}");
    assertEquals(EventTransportStrategy.defaults(), defaulted.transports());

    SubscribeMessage configured =
        SubscribeMessage.fromJson("{\"services\":[\"herdr\"],\"transports\":[\"sse\",\"pull\"]}");
    assertEquals(
        List.of(EventTransportKind.SSE, EventTransportKind.PULL),
        configured.transports().transports());

    assertThrows(
        IllegalArgumentException.class,
        () -> SubscribeMessage.fromJson("{\"services\":[\"herdr\"],\"transports\":[\"pigeon\"]}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> SubscribeMessage.fromJson("{\"services\":[\"herdr\"],\"transports\":[]}"));
  }

  private static void wssSubscribeSelectsConfiguredTransportWithFallbackAndFailsClosed(
      Path databaseFile) throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      Socket fallback =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token.token());
      try {
        TestWebSocketClient.sendText(
            fallback, "{\"services\":[\"herdr\"],\"transports\":[\"sse\",\"wss\"]}");
        JsonObject ack = readJson(fallback.getInputStream());
        assertEquals("subscribed", ack.requireString("type"));
        JsonObject snapshot = readJson(fallback.getInputStream());
        assertEquals("snapshot", snapshot.requireString("type"));
      } finally {
        fallback.close();
      }

      Socket refused =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.token.token());
      try {
        TestWebSocketClient.sendText(
            refused, "{\"services\":[\"herdr\"],\"transports\":[\"sse\"]}");
        JsonObject error = readJson(refused.getInputStream());
        assertEquals("error", error.requireString("type"));
        assertEquals("bad_request", error.requireString("code"));
        assertContains(error.requireString("reason"), "no viable transport");
        Frame close = TestWebSocketClient.readFrame(refused.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_CLOSE, close.opcode());
        assertEquals(1002, TestWebSocketClient.closeStatus(close));
      } finally {
        refused.close();
      }
    }
  }

  private static void sseStreamUsesConfiguredTransportSelectionFailClosed(Path databaseFile)
      throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      String ticket = issueTicket(fixture.router, fixture.token.token());

      try (Socket refused = openSse(server, ticket, "service=herdr&transports=wss")) {
        String head = TestWebSocketClient.readHead(refused.getInputStream());
        assertTrue(head.startsWith("HTTP/1.1 400"), "unsupported transport SSE status: " + head);
      }

      String secondTicket = issueTicket(fixture.router, fixture.token.token());
      try (Socket accepted =
          openSse(server, secondTicket, "service=herdr&transports=wss,sse,pull")) {
        String head = TestWebSocketClient.readHead(accepted.getInputStream());
        assertTrue(head.startsWith("HTTP/1.1 200 OK\r\n"), "SSE fallback status: " + head);
        assertEquals("snapshot", readSseEvent(accepted.getInputStream()).event());
      }
    }
  }

  private record SseEvent(String event) {}

  private static SseEvent readSseEvent(InputStream in) throws IOException {
    String event = "";
    while (true) {
      String line = readLine(in);
      if (line.isEmpty()) {
        if (!event.isEmpty()) {
          return new SseEvent(event);
        }
        continue;
      }
      if (line.startsWith("event:")) {
        event = line.substring("event:".length()).trim();
      }
    }
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    while (true) {
      int b = in.read();
      if (b == -1) {
        throw new IOException("stream closed before line end");
      }
      if (b == '\n') {
        break;
      }
      line.write(b);
    }
    String text = line.toString(StandardCharsets.UTF_8);
    return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
  }

  private static Socket openSse(HttpServer server, String ticket, String query) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
    socket.setSoTimeout(3000);
    String request =
        "GET /_events/sse?ticket=" + ticket + "&" + query + " HTTP/1.1\r\nHost: localhost\r\n\r\n";
    socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
    socket.getOutputStream().flush();
    return socket;
  }

  private static String issueTicket(RouterHandler router, String bearer) throws Exception {
    Response response =
        router.handle(
            new Request(
                "POST",
                "/_events/ticket",
                Map.of("Authorization", "Bearer " + bearer),
                new byte[0]));
    assertEquals(200, response.status());
    return JsonObject.parse(new String(response.body(), StandardCharsets.UTF_8))
        .requireString("ticket");
  }

  private static JsonObject readJson(InputStream in) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(in);
    assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
    return JsonObject.parse(new String(frame.payload(), StandardCharsets.UTF_8));
  }

  private static final class Fixture implements AutoCloseable {
    private final Path directory;
    private final GadgetToken token = GadgetToken.generate();
    private final RouterHandler router;
    private final HttpServer server;

    Fixture(Path databaseFile) throws IOException {
      directory = databaseFile.getParent();
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
      gadgets.create(new Gadget("laptop-agent", Provider.NIXOS, Optional.of(token.tokenHash())));
      SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
      endpoints.flip(endpoint());
      TokenVerifier verifier = token.token()::equals;
      router =
          new RouterHandler(
              database,
              new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime),
              verifier,
              new TunnelProviderRegistry(),
              new SessionStore(),
              BuiltInEventTransports.registry());
      HttpServer.Handler handler = new TokenAuth(router, verifier);
      server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
      server.start();
    }

    HttpServer server() {
      return server;
    }

    @Override
    public void close() throws IOException {
      server.close();
    }
  }

  private static Endpoint endpoint() {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of());
  }

  private static EventTransportCapabilities wssCapabilities() {
    return new EventTransportCapabilities(true, true, true, "websocket");
  }

  private static EventTransportCapabilities pullCapabilities() {
    return new EventTransportCapabilities(false, false, false, "pull");
  }

  private static class FakeTransport implements EventTransport {
    private final EventTransportKind kind;
    private final EventTransportCapabilities capabilities;

    FakeTransport(EventTransportKind kind, EventTransportCapabilities capabilities) {
      this.kind = kind;
      this.capabilities = capabilities;
    }

    @Override
    public EventTransportKind kind() {
      return kind;
    }

    @Override
    public EventTransportCapabilities capabilities() {
      return capabilities;
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    if (!Files.exists(directory)) {
      return;
    }
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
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

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
