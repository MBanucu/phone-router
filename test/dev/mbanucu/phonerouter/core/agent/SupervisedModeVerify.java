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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Live fixture for scripts/verify-supervised-mode.sh: the phone sends a provider order and deadline
 * over /_agent, a stub agent executes the order and ACKs, and an ignored order escalates.
 */
public final class SupervisedModeVerify {
  private static final String TOKEN = "verify-supervised-token";
  private static final String GADGET = "laptop-agent";
  private static final String SERVICE = "herdr";
  private static final long SWEEP_INTERVAL_MILLIS = 20L;
  private static final long POLL_MILLIS = 10L;
  private static final long WAIT_TIMEOUT_MILLIS = 5_000L;
  private static final long ACKED_DEADLINE_MILLIS = 500L;
  private static final long IGNORED_DEADLINE_MILLIS = 500L;
  private static final List<String> ESCALATED = new CopyOnWriteArrayList<>();
  private static final AtomicLong LAST_SWEEP_MILLIS = new AtomicLong();
  private static final Object DATABASE_LOCK = new Object();

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-supervised-verify");
    SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("verify.db"));
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint(System.currentTimeMillis()));
    AgentCommandChannel channel = new AgentCommandChannel(endpoints);
    startEscalationSweeper(channel);
    AgentService service =
        new AgentService(endpoints, channel, System::currentTimeMillis, 15 * 60 * 1000L);
    AgentEndpoint agentEndpoint = new AgentEndpoint(service, new TokenGadgetLookup(database));
    HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(), 0, new TokenAuth(agentEndpoint, TOKEN::equals));
    server.start();
    try {
      try (Socket socket = TestWebSocketClient.upgradedSocket(server, "/_agent", TOKEN)) {
        awaitAgentReady(socket);
        verifyStubExecutesOrderAndAcks(socket, channel, endpoints);
        verifyIgnoredOrderEscalates(socket, channel, endpoints);
      }
      System.out.println("PASS verify-supervised-mode");
    } finally {
      server.close();
      deleteRecursively(directory);
    }
  }

  private static void verifyStubExecutesOrderAndAcks(
      Socket socket, AgentCommandChannel channel, SqliteEndpointDao endpoints) throws Exception {
    long deadline = System.currentTimeMillis() + ACKED_DEADLINE_MILLIS;
    AgentCommand sent =
        channel.supervise(
            GADGET,
            SERVICE,
            List.of(TunnelProvider.PINGGY, TunnelProvider.CLOUDFLARE_QUICK),
            deadline);
    AgentCommand received = readCommand(socket);
    require(sent.equals(received), "agent received a different order: " + received);
    require(received.type() == CommandType.SUPERVISE, "expected supervise command");
    System.out.println("PHONE_SENT " + received.toJson());

    List<String> attempts = new ArrayList<>();
    SupervisedExecutor executor = new SupervisedExecutor(System::currentTimeMillis);
    TunnelProvider selected =
        executor.execute(
            received,
            provider -> {
              attempts.add(provider.wireValue());
              if (provider == TunnelProvider.PINGGY) {
                throw new IllegalStateException("pinggy spawn failed");
              }
            });
    require(selected == TunnelProvider.CLOUDFLARE_QUICK, "expected fallback selection");
    System.out.println("AGENT_EXECUTED attempts=" + attempts + " selected=" + selected.wireValue());

    CommandAck ack = new CommandAck(received.commandId(), received.service());
    TestWebSocketClient.sendText(socket, ack.toJson());
    awaitPendingCleared(channel, received.commandId());
    System.out.println("AGENT_ACK " + ack.toJson());
    awaitSweepPast(deadline);
    boolean present;
    synchronized (DATABASE_LOCK) {
      present = endpoints.findByService(SERVICE).isPresent();
    }
    require(present, "ACKed endpoint was withdrawn at deadline");
    require(!ESCALATED.contains(received.commandId()), "ACKed supervise order was escalated");
    System.out.println("ACK_KEPT_ENDPOINT deadline=" + deadline);
  }

  private static void verifyIgnoredOrderEscalates(
      Socket socket, AgentCommandChannel channel, SqliteEndpointDao endpoints) throws Exception {
    long deadline = System.currentTimeMillis() + IGNORED_DEADLINE_MILLIS;
    AgentCommand sent =
        channel.supervise(GADGET, SERVICE, List.of(TunnelProvider.CLOUDFLARE_QUICK), deadline);
    AgentCommand received = readCommand(socket);
    require(sent.equals(received), "agent received a different ignored order: " + received);
    System.out.println("PHONE_SENT_IGNORED " + received.toJson());

    long limit = System.currentTimeMillis() + WAIT_TIMEOUT_MILLIS;
    while (!ESCALATED.contains(received.commandId()) && System.currentTimeMillis() < limit) {
      Thread.sleep(SWEEP_INTERVAL_MILLIS);
    }
    require(ESCALATED.contains(received.commandId()), "ignored supervise order was not escalated");
    boolean present;
    synchronized (DATABASE_LOCK) {
      present = endpoints.findByService(SERVICE).isPresent();
    }
    require(!present, "ignored supervise order did not withdraw");
    System.out.println(
        "NO_ACK_ESCALATED commandId=" + received.commandId() + " deadline=" + deadline);
  }

  private static AgentCommand readCommand(Socket socket) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
    require(frame.opcode() == TestWebSocketClient.OPCODE_TEXT, "expected a text command frame");
    return AgentCommand.fromJson(new String(frame.payload(), StandardCharsets.UTF_8));
  }

  private static void awaitAgentReady(Socket socket) throws IOException {
    TestWebSocketClient.sendText(
        socket,
        "{\"type\":\"manifest\",\"service\":\"ready\",\"tunnelOwner\":\"service\","
            + "\"prefer\":[],\"constraints\":{},\"upstream\":\"https://ready.example\"}");
    Frame admission = TestWebSocketClient.readFrame(socket.getInputStream());
    require(
        admission.opcode() == TestWebSocketClient.OPCODE_TEXT
            && new String(admission.payload(), StandardCharsets.UTF_8)
                .contains("\"admitted\":true"),
        "agent socket not ready");
  }

  private static void awaitPendingCleared(AgentCommandChannel channel, String commandId)
      throws InterruptedException {
    long limit = System.nanoTime() + WAIT_TIMEOUT_MILLIS * 1_000_000L;
    while (channel.isPending(commandId) && System.nanoTime() < limit) {
      Thread.sleep(POLL_MILLIS);
    }
    require(!channel.isPending(commandId), "ACK was not processed for command " + commandId);
  }

  private static void awaitSweepPast(long deadline) throws InterruptedException {
    long limit = System.currentTimeMillis() + WAIT_TIMEOUT_MILLIS;
    while (LAST_SWEEP_MILLIS.get() < deadline && System.currentTimeMillis() < limit) {
      Thread.sleep(SWEEP_INTERVAL_MILLIS);
    }
    require(
        LAST_SWEEP_MILLIS.get() >= deadline, "deadline sweeper did not pass deadline " + deadline);
  }

  private static void startEscalationSweeper(AgentCommandChannel channel) {
    Thread sweeper =
        new Thread(
            () -> {
              while (true) {
                long now = System.currentTimeMillis();
                synchronized (DATABASE_LOCK) {
                  for (AgentCommand command : channel.escalateOverdue(now)) {
                    ESCALATED.add(command.commandId());
                  }
                }
                LAST_SWEEP_MILLIS.set(now);
                try {
                  Thread.sleep(SWEEP_INTERVAL_MILLIS);
                } catch (InterruptedException interrupted) {
                  return;
                }
              }
            },
            "supervise-deadline-sweeper");
    sweeper.setDaemon(true);
    sweeper.start();
  }

  private static Endpoint endpoint(long now) {
    return new Endpoint(
        SERVICE,
        GADGET,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        now,
        now + 300_000L,
        EndpointHealth.HEALTHY,
        now + 100_000L,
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

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
