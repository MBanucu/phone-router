package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** JVM tests for the strict on-demand lease wire messages and directory-side broker. */
public final class OnDemandLeaseProtocolTest {
  private static final String GADGET = "laptop-agent";
  private static final String TOKEN = "gadget-secret";
  private static final String SERVICE = "herdr";
  private static final long NOW = 1_700_000_000_000L;
  private static final long DEADLINE = NOW + 3_000L;
  private static final long EXPIRES_AT = NOW + 60_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-lease-protocol-test");
    try {
      parsesAndSerializesExactWireMessages();
      rejectsMalformedFieldsAndTypes();
      brokerMatchesResponseAndErrorByRequest();
      brokerIgnoresForeignMismatchedLateAndDisconnectedReplies();
      liveAgentSocketRoundTripsLeaseMessages(directory.resolve("live.db"));
      malformedReplyClosesAgentSocket(directory.resolve("malformed.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS OnDemandLeaseProtocolTest");
  }

  private static void parsesAndSerializesExactWireMessages() {
    String requestJson =
        "{\"type\":\"lease.request\",\"requestId\":\"req-1\",\"service\":\"site.dir\","
            + "\"deadline\":1700000003000}";
    OnDemandLeaseRequest request = OnDemandLeaseRequest.fromJson(requestJson);
    assertEquals("req-1", request.requestId());
    assertEquals("site.dir", request.service());
    assertEquals(1_700_000_003_000L, request.deadline());
    assertEquals(requestJson, request.toJson());

    String responseJson =
        "{\"type\":\"lease.response\",\"requestId\":\"req-1\",\"service\":\"site.dir\","
            + "\"provider\":\"cloudflare-quick\",\"endpoint\":\"https://site.trycloudflare.com\","
            + "\"generation\":2,\"expiresAt\":1700000060000}";
    OnDemandLeaseResponse response = OnDemandLeaseResponse.fromJson(responseJson);
    assertEquals("req-1", response.requestId());
    assertEquals("site.dir", response.service());
    assertEquals(TunnelProvider.CLOUDFLARE_QUICK, response.provider());
    assertEquals("https://site.trycloudflare.com", response.endpoint());
    assertEquals(2L, response.generation());
    assertEquals(1_700_000_060_000L, response.expiresAt());
    assertEquals(responseJson, response.toJson());
    assertEquals(
        new OnDemandLease(
            "site.dir",
            TunnelProvider.CLOUDFLARE_QUICK,
            "https://site.trycloudflare.com",
            2L,
            1_700_000_060_000L),
        response.toLease());

    String errorJson =
        "{\"type\":\"lease.error\",\"requestId\":\"req-1\",\"service\":\"site.dir\","
            + "\"code\":\"unavailable\",\"reason\":\"lease not running\"}";
    OnDemandLeaseError error = OnDemandLeaseError.fromJson(errorJson);
    assertEquals("req-1", error.requestId());
    assertEquals("site.dir", error.service());
    assertEquals("unavailable", error.code());
    assertEquals("lease not running", error.reason());
    assertEquals(errorJson, error.toJson());
  }

  private static void rejectsMalformedFieldsAndTypes() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OnDemandLeaseRequest.fromJson(
                "{\"type\":\"lease.request\",\"requestId\":\"req-1\",\"service\":\"site.dir\"}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OnDemandLeaseRequest.fromJson(
                "{\"type\":\"lease.request\",\"requestId\":\"req-1\",\"service\":\"site.dir\","
                    + "\"deadline\":1,\"extra\":true}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OnDemandLeaseRequest.fromJson(
                "{\"type\":\"command\",\"requestId\":\"req-1\",\"service\":\"site.dir\",\"deadline\":1}"));
    assertThrows(
        IllegalArgumentException.class, () -> new OnDemandLeaseRequest(" ", "site.dir", 1L));
    assertThrows(
        IllegalArgumentException.class, () -> new OnDemandLeaseRequest("req 1", "site.dir", 1L));
    assertThrows(
        IllegalArgumentException.class, () -> new OnDemandLeaseRequest("req-1", "Site.Dir", 1L));
    assertThrows(
        IllegalArgumentException.class, () -> new OnDemandLeaseRequest("req-1", "site.dir", 0L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OnDemandLeaseResponse(
                "req-1", "site.dir", null, "https://site.example", 1L, EXPIRES_AT));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OnDemandLeaseResponse(
                "req-1", "site.dir", TunnelProvider.AUTO, "https://site.example", 1L, EXPIRES_AT));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OnDemandLeaseResponse(
                "req-1",
                "site.dir",
                TunnelProvider.PINGGY,
                "tcp://site.pinggy.link",
                1L,
                EXPIRES_AT));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OnDemandLeaseResponse(
                "req-1",
                "site.dir",
                TunnelProvider.PINGGY,
                "https://site.example",
                0L,
                EXPIRES_AT));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OnDemandLeaseResponse(
                "req-1", "site.dir", TunnelProvider.PINGGY, "https://site.example", 1L, 0L));
    assertThrows(
        IllegalArgumentException.class,
        () -> new OnDemandLeaseError("req-1", "site.dir", "", "lease not running"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new OnDemandLeaseError("req-1", "site.dir", "bad\ncode", "lease not running"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new OnDemandLeaseError("req-1", "site.dir", "x".repeat(65), "lease not running"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new OnDemandLeaseError("req-1", "site.dir", "unavailable", "x".repeat(257)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            OnDemandLeaseError.fromJson(
                "{\"type\":\"lease.error\",\"requestId\":\"req-1\",\"service\":\"site.dir\","
                    + "\"code\":\"unavailable\",\"reason\":\"lease not running\",\"extra\":true}"));
  }

  private static void brokerMatchesResponseAndErrorByRequest() {
    List<String> sent = new ArrayList<>();
    OnDemandLeaseBroker broker = new OnDemandLeaseBroker(() -> NOW, () -> "req-1");
    broker.connect(
        GADGET,
        json -> {
          sent.add(json);
          OnDemandLeaseRequest request = OnDemandLeaseRequest.fromJson(json);
          broker.deliver(
              GADGET,
              JsonObject.parse(
                  new OnDemandLeaseResponse(
                          request.requestId(),
                          request.service(),
                          TunnelProvider.CLOUDFLARE_QUICK,
                          "https://herdr.example",
                          2L,
                          EXPIRES_AT)
                      .toJson()));
        });

    Optional<OnDemandLease> lease = broker.request(GADGET, SERVICE, 1_000L);

    assertEquals(
        Optional.of(
            new OnDemandLease(
                SERVICE, TunnelProvider.CLOUDFLARE_QUICK, "https://herdr.example", 2L, EXPIRES_AT)),
        lease);
    assertEquals(1, sent.size());
    assertEquals("req-1", OnDemandLeaseRequest.fromJson(sent.get(0)).requestId());

    List<String> errorSent = new ArrayList<>();
    OnDemandLeaseBroker failing = new OnDemandLeaseBroker(() -> NOW, () -> "req-2");
    failing.connect(
        GADGET,
        json -> {
          errorSent.add(json);
          OnDemandLeaseRequest request = OnDemandLeaseRequest.fromJson(json);
          failing.deliver(
              GADGET,
              JsonObject.parse(
                  new OnDemandLeaseError(
                          request.requestId(),
                          request.service(),
                          "not_found",
                          "service not configured")
                      .toJson()));
        });

    assertEquals(Optional.empty(), failing.request(GADGET, SERVICE, 1_000L));
    assertEquals(1, errorSent.size());
  }

  private static void brokerIgnoresForeignMismatchedLateAndDisconnectedReplies() {
    OnDemandLeaseBroker broker = new OnDemandLeaseBroker(() -> NOW, () -> "req-foreign");
    broker.connect(
        GADGET,
        json -> {
          OnDemandLeaseRequest request = OnDemandLeaseRequest.fromJson(json);
          broker.deliver(
              "other-agent",
              JsonObject.parse(
                  new OnDemandLeaseResponse(
                          request.requestId(),
                          request.service(),
                          TunnelProvider.CLOUDFLARE_QUICK,
                          "https://herdr.example",
                          1L,
                          EXPIRES_AT)
                      .toJson()));
        });
    assertEquals(Optional.empty(), broker.request(GADGET, SERVICE, 20L));

    OnDemandLeaseBroker wrongServiceBroker =
        new OnDemandLeaseBroker(() -> NOW, () -> "req-wrong-service");
    wrongServiceBroker.connect(
        GADGET,
        json -> {
          OnDemandLeaseRequest request = OnDemandLeaseRequest.fromJson(json);
          wrongServiceBroker.deliver(
              GADGET,
              JsonObject.parse(
                  new OnDemandLeaseResponse(
                          request.requestId(),
                          "other",
                          TunnelProvider.CLOUDFLARE_QUICK,
                          "https://other.example",
                          1L,
                          EXPIRES_AT)
                      .toJson()));
        });
    assertEquals(Optional.empty(), wrongServiceBroker.request(GADGET, SERVICE, 20L));

    AtomicLong clock = new AtomicLong(NOW);
    OnDemandLeaseBroker lateBroker = new OnDemandLeaseBroker(clock::get, () -> "req-late");
    lateBroker.connect(
        GADGET,
        json -> {
          OnDemandLeaseRequest request = OnDemandLeaseRequest.fromJson(json);
          clock.set(request.deadline());
          lateBroker.deliver(
              GADGET,
              JsonObject.parse(
                  new OnDemandLeaseResponse(
                          request.requestId(),
                          request.service(),
                          TunnelProvider.CLOUDFLARE_QUICK,
                          "https://herdr.example",
                          1L,
                          EXPIRES_AT)
                      .toJson()));
        });
    assertEquals(Optional.empty(), lateBroker.request(GADGET, SERVICE, 1_000L));

    OnDemandLeaseBroker closingBroker = new OnDemandLeaseBroker(() -> NOW, () -> "req-close");
    OnDemandLeaseBroker.Connection[] connection = new OnDemandLeaseBroker.Connection[1];
    connection[0] = closingBroker.connect(GADGET, json -> connection[0].close());
    assertEquals(Optional.empty(), closingBroker.request(GADGET, SERVICE, 1_000L));
  }

  private static void liveAgentSocketRoundTripsLeaseMessages(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    AgentEndpoint endpoint =
        new AgentEndpoint(fixture.service, new TokenGadgetLookup(fixture.database));
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, endpoint);
    server.start();
    try {
      Socket socket = TestWebSocketClient.upgradedSocket(server, "/_agent", TOKEN);
      try {
        TestWebSocketClient.sendText(socket, manifestJson(SERVICE));
        Frame admission = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_TEXT, admission.opcode());
        assertTrue(
            new String(admission.payload(), StandardCharsets.UTF_8).contains("\"admitted\":true"),
            "manifest must be admitted before lease request");

        AtomicReference<Optional<OnDemandLease>> result = new AtomicReference<>();
        Thread requester =
            new Thread(() -> result.set(fixture.service.leases().request(GADGET, SERVICE, 2_000L)));
        requester.start();
        Frame requestFrame = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_TEXT, requestFrame.opcode());
        OnDemandLeaseRequest request =
            OnDemandLeaseRequest.fromJson(
                new String(requestFrame.payload(), StandardCharsets.UTF_8));
        assertEquals(SERVICE, request.service());
        assertTrue(request.deadline() > NOW, "request deadline must be in the future");

        TestWebSocketClient.sendText(
            socket,
            new OnDemandLeaseResponse(
                    request.requestId(),
                    SERVICE,
                    TunnelProvider.CLOUDFLARE_QUICK,
                    "https://live.example",
                    2L,
                    EXPIRES_AT)
                .toJson());
        requester.join(2_000L);
        assertTrue(!requester.isAlive(), "lease broker request must finish after response");
        assertEquals(
            Optional.of(
                new OnDemandLease(
                    SERVICE,
                    TunnelProvider.CLOUDFLARE_QUICK,
                    "https://live.example",
                    2L,
                    EXPIRES_AT)),
            result.get());

        TestWebSocketClient.sendText(
            socket,
            new OnDemandLeaseError(request.requestId(), SERVICE, "unavailable", "late reply")
                .toJson());
        TestWebSocketClient.sendText(socket, manifestJson("other"));
        Frame reply = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_TEXT, reply.opcode());
        assertTrue(
            new String(reply.payload(), StandardCharsets.UTF_8).contains("\"admitted\":true"),
            "socket must keep serving after unmatched lease replies");
        TestWebSocketClient.sendClose(socket);
      } finally {
        socket.close();
      }
    } finally {
      server.close();
    }
  }

  private static void malformedReplyClosesAgentSocket(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    AgentEndpoint endpoint =
        new AgentEndpoint(fixture.service, new TokenGadgetLookup(fixture.database));
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, endpoint);
    server.start();
    try {
      Socket socket = TestWebSocketClient.upgradedSocket(server, "/_agent", TOKEN);
      try {
        TestWebSocketClient.sendText(socket, manifestJson(SERVICE));
        TestWebSocketClient.readFrame(socket.getInputStream());

        TestWebSocketClient.sendText(
            socket,
            "{\"type\":\"lease.response\",\"requestId\":\"req-1\",\"service\":\"herdr\","
                + "\"provider\":\"cloudflare-quick\",\"endpoint\":\"https://herdr.example\","
                + "\"generation\":1,\"expiresAt\":1700000060000,\"extra\":true}");
        Frame error = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_TEXT, error.opcode());
        String body = new String(error.payload(), StandardCharsets.UTF_8);
        assertTrue(body.contains("\"type\":\"error\""), "malformed reply error frame: " + body);
        Frame close = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_CLOSE, close.opcode());
        int status = ((close.payload()[0] & 0xFF) << 8) | (close.payload()[1] & 0xFF);
        assertEquals(1002, status);
      } finally {
        socket.close();
      }
    } finally {
      server.close();
    }
  }

  private static String manifestJson(String service) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", "manifest");
    fields.put("service", service);
    fields.put("tunnelOwner", "service");
    fields.put("prefer", List.of());
    fields.put("constraints", Map.of());
    fields.put("upstream", "https://ready.example");
    return Json.stringify(fields);
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    AgentService service =
        new AgentService(endpoints, () -> NOW, ManifestAdmission.DEFAULT_LEASE_MILLIS);
    return new Fixture(database, service);
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final AgentService service;

    Fixture(SqliteCliDatabase database, AgentService service) {
      this.database = database;
      this.service = service;
    }
  }

  private static <T extends Throwable> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (Throwable thrown) {
      if (type.isInstance(thrown)) {
        return type.cast(thrown);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + thrown, thrown);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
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
