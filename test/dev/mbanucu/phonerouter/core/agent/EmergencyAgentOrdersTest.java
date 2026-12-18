package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for leak rotate-all and kill teardown orders sent to connected agents. */
public final class EmergencyAgentOrdersTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;
  private static final long DEADLINE = NOW + 15_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-emergency-agent-orders-test");
    try {
      rotateAllOrdersOnlyAgentOwnedEndpoints();
      teardownAllOrdersTeardownAndWithdrawsAgentEndpoints(directory.resolve("teardown.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS EmergencyAgentOrdersTest");
  }

  private static void rotateAllOrdersOnlyAgentOwnedEndpoints() throws Exception {
    Path databaseFile =
        Files.createTempDirectory("phone-router-emergency-rotate-test").resolve("rotate.db");
    Fixture fixture = fixture(databaseFile);
    List<String> sent = new ArrayList<>();
    fixture.service.commands().connect("laptop-agent", sent::add);

    List<AgentCommand> commands = fixture.service.rotateAll(DEADLINE);

    assertEquals(1, commands.size());
    AgentCommand command = commands.get(0);
    assertEquals("agent-svc", command.service());
    assertEquals(CommandType.ROTATE_NOW, command.type());
    assertEquals(DEADLINE, command.deadline());
    assertEquals(1, sent.size());
    JsonObject frame = JsonObject.parse(sent.get(0));
    assertEquals("rotate-now", frame.requireString("command"));
    assertEquals("agent-svc", frame.requireString("service"));
    assertEquals(
        Optional.of("managed-svc"),
        fixture.endpoints.findByService("managed-svc").map(Endpoint::service));
    deleteRecursively(databaseFile.getParent());
  }

  private static void teardownAllOrdersTeardownAndWithdrawsAgentEndpoints(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<String> sent = new ArrayList<>();
    fixture.service.commands().connect("laptop-agent", sent::add);

    List<AgentCommand> commands = fixture.service.teardownAll(DEADLINE);

    assertEquals(1, commands.size());
    assertEquals("agent-svc", commands.get(0).service());
    assertEquals(CommandType.TEARDOWN, commands.get(0).type());
    assertEquals(1, sent.size());
    assertEquals("teardown", JsonObject.parse(sent.get(0)).requireString("command"));
    assertEquals(Optional.empty(), fixture.endpoints.findByService("agent-svc"));
    assertEquals(
        Optional.of("managed-svc"),
        fixture.endpoints.findByService("managed-svc").map(Endpoint::service));
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint("managed-svc", "phone"));
    endpoints.flip(endpoint("agent-svc", "laptop-agent"));
    AtomicInteger ids = new AtomicInteger();
    AgentCommandChannel channel =
        new AgentCommandChannel(endpoints, () -> "command-" + ids.incrementAndGet());
    return new Fixture(endpoints, new AgentService(endpoints, channel, () -> NOW, 60_000L));
  }

  private static Endpoint endpoint(String service, String gadget) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://" + service + ".example",
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        EXPIRES_AT,
        Optional.empty(),
        List.of());
  }

  private static void deleteRecursively(Path directory) throws IOException {
    if (directory == null || !Files.exists(directory)) {
      return;
    }
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private record Fixture(SqliteEndpointDao endpoints, AgentService service) {}

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
