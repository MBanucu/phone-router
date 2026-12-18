package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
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
import dev.mbanucu.phonerouter.core.tunnel.CloudflaredRunner;
import dev.mbanucu.phonerouter.core.tunnel.PinggyRunner;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderQuota;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for phone-sent supervised provider orders and the stub agent executor. */
public final class SupervisedModeTest {
  private static final String GADGET = "laptop-agent";
  private static final String TOKEN = "gadget-secret";
  private static final String SERVICE = "herdr";
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;
  private static final long DEADLINE = NOW + 15_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-supervised-test");
    try {
      channelSendsProviderOrderAndDeadline(directory.resolve("channel.db"));
      supervisedModeSendsSelectorOrder(directory.resolve("selector.db"));
      supervisedModeRejectsNoViableProvider(directory.resolve("none.db"));
      executorFailsOverInProviderOrder();
      executorRejectsExpiredDeadline();
      executorFailsWhenEveryProviderFails();
      executorStopsWhenDeadlinePassesBetweenAttempts();
      executorRejectsNonSuperviseCommands();
      invalidSuperviseOrdersAreRejected(directory.resolve("invalid.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS SupervisedModeTest");
  }

  private static void channelSendsProviderOrderAndDeadline(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<String> sent = new ArrayList<>();
    fixture.channel.connect(GADGET, sent::add);

    AgentCommand command =
        fixture.channel.supervise(
            GADGET,
            SERVICE,
            List.of(TunnelProvider.PINGGY, TunnelProvider.CLOUDFLARE_QUICK),
            DEADLINE);

    assertEquals(1, sent.size());
    AgentCommand received = AgentCommand.fromJson(sent.get(0));
    assertEquals(command, received);
    assertEquals(CommandType.SUPERVISE, received.type());
    assertEquals(
        List.of(TunnelProvider.PINGGY, TunnelProvider.CLOUDFLARE_QUICK), received.providerOrder());
    assertEquals(DEADLINE, received.deadline());
    boolean acked =
        fixture.channel.acknowledge(
            GADGET, new CommandAck(command.commandId(), command.service()), NOW);
    assertTrue(acked, "ACK should clear the supervised order");
    assertEquals(List.of(), fixture.channel.escalateOverdue(DEADLINE));
    assertTrue(fixture.endpoints.findByService(SERVICE).isPresent(), "ACKed endpoint must stay");
  }

  private static void supervisedModeSendsSelectorOrder(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<String> sent = new ArrayList<>();
    fixture.channel.connect(GADGET, sent::add);
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    registry.register(PinggyRunner.http(() -> NOW));
    registry.register(new CloudflaredRunner());
    SqliteAuditDao auditLog = new SqliteAuditDao(fixture.database);
    ProviderSelector selector =
        new ProviderSelector(registry, ProviderQuota.allAvailable(), auditLog);
    SupervisedMode mode = new SupervisedMode(fixture.channel, selector, () -> NOW);
    ProviderStrategy strategy =
        new ProviderStrategy(
            List.of(TunnelProvider.PINGGY, TunnelProvider.CLOUDFLARE_QUICK),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false));

    AgentCommand command = mode.order(GADGET, SERVICE, strategy, DEADLINE);

    AgentCommand received = AgentCommand.fromJson(sent.get(0));
    assertEquals(command, received);
    assertEquals(
        List.of(TunnelProvider.PINGGY, TunnelProvider.CLOUDFLARE_QUICK), received.providerOrder());
    assertEquals(DEADLINE, received.deadline());
    assertEquals(CommandType.SUPERVISE, received.type());
    List<AuditEntry> audits = auditLog.findAll();
    assertEquals("selected pinggy", audits.get(audits.size() - 1).reason());
  }

  private static void supervisedModeRejectsNoViableProvider(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<String> sent = new ArrayList<>();
    fixture.channel.connect(GADGET, sent::add);
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    registry.register(PinggyRunner.http(() -> NOW));
    ProviderSelector selector =
        new ProviderSelector(
            registry, ProviderQuota.allAvailable(), new SqliteAuditDao(fixture.database));
    SupervisedMode mode = new SupervisedMode(fixture.channel, selector, () -> NOW);
    ProviderStrategy strategy =
        new ProviderStrategy(
            List.of(TunnelProvider.CLOUDFLARE_QUICK),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false));

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class, () -> mode.order(GADGET, SERVICE, strategy, DEADLINE));

    assertContains("no viable tunnel provider", error.getMessage());
    assertEquals(List.of(), sent);
  }

  private static void executorFailsOverInProviderOrder() {
    AtomicLong clock = new AtomicLong(NOW);
    SupervisedExecutor executor = new SupervisedExecutor(clock::get);
    List<TunnelProvider> attempts = new ArrayList<>();
    AgentCommand command =
        new AgentCommand(
            "cmd-1",
            SERVICE,
            CommandType.SUPERVISE,
            DEADLINE,
            List.of(TunnelProvider.PINGGY, TunnelProvider.SERVEO, TunnelProvider.CLOUDFLARE_QUICK));

    TunnelProvider selected =
        executor.execute(
            command,
            provider -> {
              attempts.add(provider);
              if (provider != TunnelProvider.CLOUDFLARE_QUICK) {
                throw new IllegalStateException("binary missing: " + provider.wireValue());
              }
            });

    assertEquals(TunnelProvider.CLOUDFLARE_QUICK, selected);
    assertEquals(
        List.of(TunnelProvider.PINGGY, TunnelProvider.SERVEO, TunnelProvider.CLOUDFLARE_QUICK),
        attempts);
  }

  private static void executorRejectsExpiredDeadline() {
    SupervisedExecutor executor = new SupervisedExecutor(() -> DEADLINE);
    AtomicInteger attempts = new AtomicInteger();
    AgentCommand command =
        new AgentCommand(
            "cmd-1", SERVICE, CommandType.SUPERVISE, DEADLINE, List.of(TunnelProvider.PINGGY));

    SupervisedOrderException error =
        assertThrows(
            SupervisedOrderException.class,
            () -> executor.execute(command, provider -> attempts.incrementAndGet()));

    assertContains("deadline", error.getMessage());
    assertEquals(0, attempts.get());
  }

  private static void executorFailsWhenEveryProviderFails() {
    SupervisedExecutor executor = new SupervisedExecutor(() -> NOW);
    List<TunnelProvider> attempts = new ArrayList<>();
    AgentCommand command =
        new AgentCommand(
            "cmd-1",
            SERVICE,
            CommandType.SUPERVISE,
            DEADLINE,
            List.of(TunnelProvider.PINGGY, TunnelProvider.SERVEO));

    SupervisedOrderException error =
        assertThrows(
            SupervisedOrderException.class,
            () ->
                executor.execute(
                    command,
                    provider -> {
                      attempts.add(provider);
                      throw new IllegalStateException("failed " + provider.wireValue());
                    }));

    assertEquals(List.of(TunnelProvider.PINGGY, TunnelProvider.SERVEO), attempts);
    assertContains("no supervise provider started", error.getMessage());
    assertContains("pinggy: failed pinggy", error.getMessage());
    assertContains("serveo: failed serveo", error.getMessage());
  }

  private static void executorStopsWhenDeadlinePassesBetweenAttempts() {
    AtomicLong clock = new AtomicLong(NOW);
    SupervisedExecutor executor = new SupervisedExecutor(clock::get);
    List<TunnelProvider> attempts = new ArrayList<>();
    AgentCommand command =
        new AgentCommand(
            "cmd-1",
            SERVICE,
            CommandType.SUPERVISE,
            DEADLINE,
            List.of(TunnelProvider.PINGGY, TunnelProvider.SERVEO));

    SupervisedOrderException error =
        assertThrows(
            SupervisedOrderException.class,
            () ->
                executor.execute(
                    command,
                    provider -> {
                      attempts.add(provider);
                      clock.set(DEADLINE);
                      throw new IllegalStateException("failed " + provider.wireValue());
                    }));

    assertEquals(List.of(TunnelProvider.PINGGY), attempts);
    assertContains("deadline", error.getMessage());
  }

  private static void executorRejectsNonSuperviseCommands() {
    SupervisedExecutor executor = new SupervisedExecutor(() -> NOW);
    AgentCommand rotate =
        new AgentCommand("cmd-1", SERVICE, CommandType.ROTATE_NOW, DEADLINE, List.of());

    assertThrows(IllegalArgumentException.class, () -> executor.execute(rotate, provider -> {}));
    assertThrows(IllegalArgumentException.class, () -> executor.execute(null, provider -> {}));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            executor.execute(
                new AgentCommand(
                    "cmd-1",
                    SERVICE,
                    CommandType.SUPERVISE,
                    DEADLINE,
                    List.of(TunnelProvider.PINGGY)),
                null));
  }

  private static void invalidSuperviseOrdersAreRejected(Path databaseFile) {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AgentCommand(
                "cmd-1", SERVICE, CommandType.SUPERVISE, DEADLINE, List.of(TunnelProvider.AUTO)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AgentCommand(
                "cmd-1",
                SERVICE,
                CommandType.SUPERVISE,
                DEADLINE,
                List.of(TunnelProvider.PINGGY, TunnelProvider.PINGGY)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AgentCommand("cmd-1", SERVICE, CommandType.SUPERVISE, DEADLINE, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AgentCommand("cmd-1", SERVICE, CommandType.SUPERVISE, DEADLINE, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AgentCommand(
                "cmd-1",
                SERVICE,
                CommandType.ROTATE_NOW,
                DEADLINE,
                List.of(TunnelProvider.PINGGY)));
    IllegalArgumentException missingProviders =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                AgentCommand.fromJson(
                    "{\"type\":\"command\",\"commandId\":\"cmd-1\",\"command\":\"supervise\","
                        + "\"service\":\"herdr\",\"deadline\":10}"));
    assertContains("providers", missingProviders.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            AgentCommand.fromJson(
                "{\"type\":\"command\",\"commandId\":\"cmd-1\",\"command\":\"rotate-now\","
                    + "\"service\":\"herdr\",\"deadline\":10,\"providers\":[\"pinggy\"]}"));

    Fixture fixture = fixture(databaseFile);
    assertThrows(
        IllegalArgumentException.class,
        () -> fixture.channel.supervise(" ", SERVICE, List.of(TunnelProvider.PINGGY), DEADLINE));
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
    endpoints.flip(endpoint());
    AtomicInteger ids = new AtomicInteger();
    AgentCommandChannel channel =
        new AgentCommandChannel(endpoints, () -> "cmd-" + ids.incrementAndGet());
    return new Fixture(database, endpoints, channel);
  }

  private static Endpoint endpoint() {
    return new Endpoint(
        SERVICE,
        GADGET,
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

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static <T extends Throwable> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (Throwable thrown) {
      if (type.isInstance(thrown)) {
        return type.cast(thrown);
      }
      throw new AssertionError(
          "expected <" + type.getSimpleName() + "> but got <" + thrown + ">", thrown);
    }
    throw new AssertionError("expected <" + type.getSimpleName() + "> but nothing was thrown");
  }

  private static void assertContains(String expectedPart, String actual) {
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
