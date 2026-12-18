package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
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
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for the phone-to-owner command channel, ACK matching, and deadline escalation. */
public final class CommandChannelTest {
  private static final String GADGET = "laptop-agent";
  private static final String TOKEN = "gadget-secret";
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;
  private static final long DEADLINE = NOW + 15_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-command-test");
    try {
      connectedAgentAckClearsDeadline(directory.resolve("ack.db"));
      missingAckEscalatesAtDeadline(directory.resolve("escalate.db"));
      mismatchedAckIsIgnored(directory.resolve("mismatch.db"));
      commandWithoutAgentConnectionEscalatesImmediately(directory.resolve("offline.db"));
      closingConnectionRemovesAgentSink(directory.resolve("disconnect.db"));
      agentSocketReceivesCommandAndAckClearsDeadline(directory.resolve("socket-ack.db"));
      agentSocketWithoutAckEscalatesAtDeadline(directory.resolve("socket-escalate.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS CommandChannelTest");
  }

  private static void connectedAgentAckClearsDeadline(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<String> sent = new ArrayList<>();
    fixture.channel.connect(GADGET, sent::add);

    AgentCommand command = fixture.channel.order(GADGET, "herdr", CommandType.ROTATE_NOW, DEADLINE);

    assertEquals(1, sent.size());
    assertEquals(command, AgentCommand.fromJson(sent.get(0)));
    boolean acked =
        fixture.channel.acknowledge(new CommandAck(command.commandId(), command.service()));
    assertTrue(acked, "ACK should match the pending command");
    assertEquals(List.of(), fixture.channel.escalateOverdue(DEADLINE));
    assertTrue(fixture.endpoints.findByService("herdr").isPresent(), "ACKed endpoint must stay");
  }

  private static void missingAckEscalatesAtDeadline(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.channel.connect(GADGET, json -> {});

    AgentCommand command = fixture.channel.order(GADGET, "herdr", CommandType.TEARDOWN, DEADLINE);

    assertEquals(List.of(), fixture.channel.escalateOverdue(DEADLINE - 1));
    assertTrue(fixture.endpoints.findByService("herdr").isPresent(), "endpoint before deadline");
    assertEquals(List.of(command), fixture.channel.escalateOverdue(DEADLINE));
    assertTrue(fixture.endpoints.findByService("herdr").isEmpty(), "escalation withdraws endpoint");
    assertEquals(List.of(), fixture.channel.escalateOverdue(DEADLINE + 1));
  }

  private static void mismatchedAckIsIgnored(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.channel.connect(GADGET, json -> {});
    AgentCommand command = fixture.channel.order(GADGET, "herdr", CommandType.REVOKE, DEADLINE);

    assertTrue(
        !fixture.channel.acknowledge(new CommandAck("other-command", "herdr")),
        "unknown command id must not ack");
    assertTrue(
        !fixture.channel.acknowledge(new CommandAck(command.commandId(), "notes")),
        "wrong service must not ack");
    assertEquals(List.of(command), fixture.channel.escalateOverdue(DEADLINE));
    assertTrue(fixture.endpoints.findByService("herdr").isEmpty(), "escalation withdraws endpoint");
  }

  private static void commandWithoutAgentConnectionEscalatesImmediately(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    fixture.channel.order(GADGET, "herdr", CommandType.ROTATE_NOW, DEADLINE);

    assertTrue(fixture.endpoints.findByService("herdr").isEmpty(), "offline owner escalates now");
    assertEquals(List.of(), fixture.channel.escalateOverdue(DEADLINE));
  }

  private static void closingConnectionRemovesAgentSink(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    AgentCommandChannel.Connection connection = fixture.channel.connect(GADGET, json -> {});

    connection.close();
    fixture.channel.order(GADGET, "herdr", CommandType.TEARDOWN, DEADLINE);

    assertTrue(fixture.endpoints.findByService("herdr").isEmpty(), "closed link escalates now");
  }

  private static void agentSocketReceivesCommandAndAckClearsDeadline(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    AgentEndpoint endpoint =
        new AgentEndpoint(fixture.channel, new TokenGadgetLookup(fixture.database));
    HttpServer server =
        new HttpServer(InetAddress.getLoopbackAddress(), 0, new TokenAuth(endpoint, TOKEN::equals));
    server.start();
    try {
      Socket socket = TestWebSocketClient.upgradedSocket(server, "/_agent", TOKEN);
      try {
        awaitAgentReady(socket);
        AgentCommand command =
            fixture.channel.order(GADGET, "herdr", CommandType.ROTATE_NOW, DEADLINE);
        Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
        AgentCommand received =
            AgentCommand.fromJson(new String(frame.payload(), StandardCharsets.UTF_8));
        assertEquals(command, received);

        TestWebSocketClient.sendText(socket, new CommandAck(command.commandId(), "herdr").toJson());
        awaitPendingCleared(fixture.channel, command.commandId());

        assertEquals(List.of(), fixture.channel.escalateOverdue(DEADLINE));
        assertTrue(fixture.endpoints.findByService("herdr").isPresent(), "ACKed endpoint stays");
        TestWebSocketClient.sendClose(socket);
        Frame close = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_CLOSE, close.opcode());
      } finally {
        socket.close();
      }
    } finally {
      server.close();
    }
  }

  private static void agentSocketWithoutAckEscalatesAtDeadline(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    AgentEndpoint endpoint =
        new AgentEndpoint(fixture.channel, new TokenGadgetLookup(fixture.database));
    HttpServer server =
        new HttpServer(InetAddress.getLoopbackAddress(), 0, new TokenAuth(endpoint, TOKEN::equals));
    server.start();
    try {
      Socket socket = TestWebSocketClient.upgradedSocket(server, "/_agent", TOKEN);
      try {
        awaitAgentReady(socket);
        AgentCommand command =
            fixture.channel.order(GADGET, "herdr", CommandType.TEARDOWN, DEADLINE);
        Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
        assertEquals(
            command, AgentCommand.fromJson(new String(frame.payload(), StandardCharsets.UTF_8)));

        assertEquals(List.of(command), fixture.channel.escalateOverdue(DEADLINE));

        assertTrue(fixture.endpoints.findByService("herdr").isEmpty(), "escalation withdraws");
      } finally {
        socket.close();
      }
    } finally {
      server.close();
    }
  }

  private static void awaitAgentReady(Socket socket) throws IOException {
    TestWebSocketClient.sendText(socket, "agent-ready");
    Frame echo = TestWebSocketClient.readFrame(socket.getInputStream());
    assertEquals(TestWebSocketClient.OPCODE_TEXT, echo.opcode());
    assertEquals("agent-ready", new String(echo.payload(), StandardCharsets.UTF_8));
  }

  private static void awaitPendingCleared(AgentCommandChannel channel, String commandId)
      throws InterruptedException {
    long limit = System.nanoTime() + 2_000_000_000L;
    while (channel.isPending(commandId) && System.nanoTime() < limit) {
      Thread.sleep(10);
    }
    if (channel.isPending(commandId)) {
      throw new AssertionError("ACK was not processed for command " + commandId);
    }
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final SqliteEndpointDao endpoints;
    final AgentCommandChannel channel;

    Fixture(SqliteCliDatabase database, SqliteEndpointDao endpoints, AgentCommandChannel channel) {
      this.database = database;
      this.endpoints = endpoints;
      this.channel = channel;
    }
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint("https://herdr.example"));
    AtomicInteger ids = new AtomicInteger();
    AgentCommandChannel channel =
        new AgentCommandChannel(endpoints, () -> "cmd-" + ids.incrementAndGet());
    return new Fixture(database, endpoints, channel);
  }

  private static Endpoint endpoint(String address) {
    return new Endpoint(
        "herdr",
        GADGET,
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
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
