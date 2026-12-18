package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;

/** JVM integration tests for directory-token provisioning and per-endpoint auth wiring. */
public final class AuthWiringTest {
  private static final String GADGET = "laptop-agent";

  public static void main(String[] args) throws Exception {
    provisionedTokenAuthenticatesAdmin();
    gadgetTokenReachesAgentEndpoint();
    directoryTokenIsRejectedAsGadget();
    unknownGadgetSocketIsClosedWithPolicyViolation();
    gadgetTokenCannotAuthenticateAdmin();
    System.out.println("PASS AuthWiringTest");
  }

  private static void provisionedTokenAuthenticatesAdmin() throws Exception {
    try (Fixture fixture = new Fixture()) {
      Response response =
          fixture.send(
              "GET",
              "/_admin/routes",
              Map.of("Authorization", "Bearer " + fixture.directoryToken()));

      assertEquals(200, response.status());
      assertEquals("[]", bodyText(response));
    }
  }

  private static void gadgetTokenReachesAgentEndpoint() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      try (Socket socket =
          TestWebSocketClient.upgradedSocket(server, "/_agent", fixture.gadgetToken())) {
        TestWebSocketClient.sendText(
            socket,
            "{\"type\":\"manifest\",\"service\":\"herdr\",\"tunnelOwner\":\"supervised\","
                + "\"prefer\":[],\"constraints\":{},\"upstream\":\"http://127.0.0.1:7681\"}");
        Frame admitted = TestWebSocketClient.readFrame(socket.getInputStream());

        assertEquals(TestWebSocketClient.OPCODE_TEXT, admitted.opcode());
        assertTrue(
            new String(admitted.payload(), StandardCharsets.UTF_8).contains("\"admitted\":true"),
            "gadget token must reach the agent protocol");
        TestWebSocketClient.sendClose(socket);
      }
    }
  }

  private static void directoryTokenIsRejectedAsGadget() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      assertClosedWithPolicyViolation(server, fixture.directoryToken());
    }
  }

  private static void unknownGadgetSocketIsClosedWithPolicyViolation() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      assertClosedWithPolicyViolation(server, GadgetToken.generate().token());
    }
  }

  private static void gadgetTokenCannotAuthenticateAdmin() throws Exception {
    try (Fixture fixture = new Fixture()) {
      Response response =
          fixture.send(
              "GET", "/_admin/routes", Map.of("Authorization", "Bearer " + fixture.gadgetToken()));

      assertEquals(401, response.status());
    }
  }

  private static void assertClosedWithPolicyViolation(HttpServer server, String token)
      throws IOException {
    try (Socket socket = TestWebSocketClient.upgradedSocket(server, "/_agent", token)) {
      Frame close = TestWebSocketClient.readFrame(socket.getInputStream());

      assertEquals(TestWebSocketClient.OPCODE_CLOSE, close.opcode());
      assertEquals(1008, TestWebSocketClient.closeStatus(close));
    }
  }

  private static final class Fixture implements AutoCloseable {
    private final Path directory;
    private final SqliteCliDatabase database;
    private final GadgetToken gadget = GadgetToken.generate();
    private final TokenHashStore hashStore = new TokenHashStore();
    private final String directoryToken;
    private final HttpServer.Handler handler;

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-auth-wiring");
      database = new SqliteCliDatabase(directory.resolve("wiring.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, java.util.List.of());
      }
      new SqliteGadgetDao(database)
          .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(gadget.tokenHash())));
      directoryToken =
          DirectoryTokenProvisioner.provisionIfMissing(hashStore)
              .orElseThrow(() -> new AssertionError("expected directory token"));
      TokenVerifier directoryVerifier = this::verifyDirectoryToken;
      RouterHandler router = new RouterHandler(database, directoryVerifier);
      this.handler = new TokenAuth(router, directoryVerifier, new FailedAuthThrottle());
    }

    String directoryToken() {
      return directoryToken;
    }

    String gadgetToken() {
      return gadget.token();
    }

    boolean verifyDirectoryToken(String candidate) {
      Optional<String> hash = hashStore.readTokenHash();
      return hash.isPresent() && !hash.get().isBlank() && GadgetToken.verify(candidate, hash.get());
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
      server.start();
      return server;
    }

    Response send(String method, String target, Map<String, String> headers) throws Exception {
      return handler.handle(new Request(method, target, headers, new byte[0]));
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

  private static final class TokenHashStore implements DirectoryTokenProvisioner.TokenHashStore {
    private String hash;

    @Override
    public Optional<String> readTokenHash() {
      return Optional.ofNullable(hash);
    }

    @Override
    public void writeTokenHash(String tokenHash) {
      this.hash = tokenHash;
    }
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
