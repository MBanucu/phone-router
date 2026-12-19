package dev.mbanucu.phonerouter.core.lease;

import dev.mbanucu.phonerouter.core.agent.AdmissionDecision;
import dev.mbanucu.phonerouter.core.agent.AgentCommand;
import dev.mbanucu.phonerouter.core.agent.AgentCommandChannel;
import dev.mbanucu.phonerouter.core.agent.AgentManifest;
import dev.mbanucu.phonerouter.core.agent.LeaseIssued;
import dev.mbanucu.phonerouter.core.agent.TunnelLease;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.CloudflaredRunner;
import dev.mbanucu.phonerouter.core.tunnel.PinggyRunner;
import dev.mbanucu.phonerouter.core.tunnel.ProviderQuota;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the directory-owned endpoint lease controller. */
public final class LeaseControllerTest {
  private static final String GADGET = "laptop-agent";
  private static final String OTHER_GADGET = "other-agent";
  private static final String SERVICE = "herdr";
  private static final long NOW = 1_700_000_000_000L;
  private static final long LEASE_MILLIS = 60_000L;
  private static final long COMMAND_TIMEOUT_MILLIS = 15_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-lease-controller-test");
    try {
      advancesLeaseFromStartThroughPublishToActive(directory.resolve("lifecycle.db"));
      rotatesDueLeaseOnceAndRetiresDrainingOnAck(directory.resolve("rotation.db"));
      renewsHealthAndRetiresOnExpiry(directory.resolve("expiry.db"));
      rejectsCrossGadgetRegistrationAndUnarmedProvider(directory.resolve("fencing.db"));
      escalatesFailingCommandFailClosed(directory.resolve("escalate.db"));
      revokesGadgetAndShutsDown(directory.resolve("shutdown.db"));
      prefersFixedProviderLifetimeForRotation(directory.resolve("lifetime.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS LeaseControllerTest");
  }

  private static void advancesLeaseFromStartThroughPublishToActive(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    AdmissionDecision decision =
        fixture.controller.admit(GADGET, manifest(), issued("lease-1", 1L, NOW + LEASE_MILLIS));

    LeaseIssued issued = (LeaseIssued) decision;
    assertEquals(List.of(TunnelProvider.CLOUDFLARE_QUICK), issued.lease().providers());
    assertEquals(1, issued.lease().templates().size());
    assertEquals(true, issued.lease().directoryRotation());
    assertEquals(
        Optional.of(LeaseState.STARTED), fixture.controller.lease(SERVICE).map(LeaseRecord::state));
    assertEquals(
        Optional.of(TunnelProvider.CLOUDFLARE_QUICK),
        fixture.controller.lease(SERVICE).orElseThrow().provider());

    fixture.controller.registered(GADGET, endpoint(1L, "https://herdr.example"), NOW + 1_000L);

    LeaseRecord active = fixture.controller.lease(SERVICE).orElseThrow();
    assertEquals(LeaseState.ACTIVE, active.state());
    assertEquals(1L, active.generation());
    assertEquals("https://herdr.example", active.endpoint().orElseThrow());
    assertEquals(
        List.of(
            LeaseState.STARTED,
            LeaseState.REGISTERED,
            LeaseState.PUBLISHED,
            LeaseState.PROBING,
            LeaseState.ACTIVE),
        fixture.controller.transitions(SERVICE).stream().map(LeaseRecord::state).toList());
  }

  private static void rotatesDueLeaseOnceAndRetiresDrainingOnAck(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.controller.admit(GADGET, manifest(), issued("lease-1", 1L, NOW + LEASE_MILLIS));
    fixture.controller.registered(GADGET, endpoint(1L, "https://one.example"), NOW + 1_000L);
    fixture.controller.heartbeat(GADGET, SERVICE, 1L, EndpointHealth.HEALTHY, NOW + 5_000L);
    List<String> sent = fixture.connect(GADGET);

    fixture.controller.tick(NOW + LEASE_MILLIS - 1L);
    assertEquals(List.of(), sent);
    fixture.controller.tick(NOW + LEASE_MILLIS);
    fixture.controller.tick(NOW + LEASE_MILLIS + 1L);

    assertEquals(1, sent.size());
    JsonObject frame = JsonObject.parse(sent.get(0));
    assertEquals("command", frame.requireString("type"));
    assertEquals("supervise", frame.requireString("command"));
    assertEquals(SERVICE, frame.requireString("service"));
    assertEquals(List.of("cloudflare-quick"), frame.requireStringList("providers"));
    AgentCommand command = AgentCommand.fromJson(sent.get(0));

    fixture.controller.registered(
        GADGET, endpoint(2L, "https://two.example"), NOW + LEASE_MILLIS + 5_000L);
    assertEquals(LeaseState.DRAINING, fixture.controller.lease(SERVICE, 1L).orElseThrow().state());
    assertEquals(LeaseState.ACTIVE, fixture.controller.lease(SERVICE, 2L).orElseThrow().state());

    fixture.controller.commandAcknowledged(GADGET, command, NOW + LEASE_MILLIS + 6_000L);
    assertEquals(LeaseState.RETIRED, fixture.controller.lease(SERVICE, 1L).orElseThrow().state());
    assertEquals(LeaseState.ACTIVE, fixture.controller.lease(SERVICE, 2L).orElseThrow().state());
    assertEquals(LeaseState.ACTIVE, fixture.controller.lease(SERVICE).orElseThrow().state());
  }

  private static void renewsHealthAndRetiresOnExpiry(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.controller.admit(GADGET, manifest(), issued("lease-1", 1L, NOW + LEASE_MILLIS));
    fixture.controller.registered(GADGET, endpoint(1L, "https://one.example"), NOW + 1_000L);

    fixture.controller.heartbeat(GADGET, SERVICE, 1L, EndpointHealth.UNHEALTHY, NOW + 10_000L);
    LeaseRecord unhealthy = fixture.controller.lease(SERVICE).orElseThrow();
    assertEquals(EndpointHealth.UNHEALTHY, unhealthy.health());
    assertEquals(NOW + 10_000L + LEASE_MILLIS, unhealthy.leaseExpiresAt());

    fixture.controller.tick(NOW + 10_000L + LEASE_MILLIS);
    assertEquals(LeaseState.RETIRED, fixture.controller.lease(SERVICE).orElseThrow().state());
  }

  private static void rejectsCrossGadgetRegistrationAndUnarmedProvider(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.controller.admit(GADGET, manifest(), issued("lease-1", 1L, NOW + LEASE_MILLIS));
    fixture.controller.registered(GADGET, endpoint(1L, "https://one.example"), NOW + 1_000L);

    assertThrows(
        IllegalStateException.class,
        () ->
            fixture.controller.registered(
                OTHER_GADGET,
                new Endpoint(
                    SERVICE,
                    OTHER_GADGET,
                    TunnelProvider.CLOUDFLARE_QUICK,
                    TunnelOwner.SUPERVISED,
                    "https://stolen.example",
                    2L,
                    NOW + 2_000L,
                    EXPIRES_AT,
                    EndpointHealth.UNKNOWN,
                    NOW + LEASE_MILLIS,
                    Optional.empty(),
                    List.of()),
                NOW + 2_000L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            fixture.controller.registered(
                GADGET,
                new Endpoint(
                    SERVICE,
                    GADGET,
                    TunnelProvider.SERVEO,
                    TunnelOwner.SUPERVISED,
                    "https://wrong-provider.example",
                    2L,
                    NOW + 2_000L,
                    EXPIRES_AT,
                    EndpointHealth.UNKNOWN,
                    NOW + LEASE_MILLIS,
                    Optional.empty(),
                    List.of()),
                NOW + 2_000L));
    assertThrows(
        IllegalStateException.class,
        () ->
            fixture.controller.registered(
                GADGET, endpoint(1L, "https://stale.example"), NOW + 2_000L));
  }

  private static void escalatesFailingCommandFailClosed(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.controller.admit(GADGET, manifest(), issued("lease-1", 1L, NOW + LEASE_MILLIS));
    fixture.controller.registered(GADGET, endpoint(1L, "https://one.example"), NOW + 1_000L);
    fixture.controller.heartbeat(GADGET, SERVICE, 1L, EndpointHealth.HEALTHY, NOW + 5_000L);
    List<String> sent = fixture.connect(GADGET);
    fixture.controller.tick(NOW + LEASE_MILLIS);
    AgentCommand command = AgentCommand.fromJson(sent.get(0));

    fixture.controller.commandEscalated(command, NOW + LEASE_MILLIS + COMMAND_TIMEOUT_MILLIS);

    assertEquals(LeaseState.RETIRED, fixture.controller.lease(SERVICE).orElseThrow().state());
  }

  private static void revokesGadgetAndShutsDown(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.controller.admit(GADGET, manifest(), issued("lease-1", 1L, NOW + LEASE_MILLIS));
    fixture.controller.registered(GADGET, endpoint(1L, "https://one.example"), NOW + 1_000L);
    fixture.controller.revokeGadget(GADGET, NOW + 2_000L);
    assertEquals(LeaseState.RETIRED, fixture.controller.lease(SERVICE).orElseThrow().state());

    Fixture second = fixture(databaseFile);
    second.controller.admit(GADGET, manifest(), issued("lease-2", 1L, NOW + LEASE_MILLIS));
    second.controller.registered(GADGET, endpoint(1L, "https://two.example"), NOW + 1_000L);
    second.controller.shutdown(NOW + 2_000L);
    assertEquals(LeaseState.RETIRED, second.controller.lease(SERVICE).orElseThrow().state());
  }

  private static void prefersFixedProviderLifetimeForRotation(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.controller.admit(
        GADGET,
        new AgentManifest(
            SERVICE,
            TunnelOwner.SUPERVISED,
            List.of(TunnelProvider.PINGGY),
            Map.of(),
            "http://127.0.0.1:7681"),
        issued("lease-1", 1L, NOW + LEASE_MILLIS));
    fixture.controller.registered(
        GADGET,
        new Endpoint(
            SERVICE,
            GADGET,
            TunnelProvider.PINGGY,
            TunnelOwner.SUPERVISED,
            "https://pinggy.example",
            1L,
            NOW + 1_000L,
            NOW + 3_600_000L,
            EndpointHealth.UNKNOWN,
            NOW + 3_600_000L,
            Optional.empty(),
            List.of()),
        NOW + 1_000L);
    List<String> sent = fixture.connect(GADGET);
    long pinggyRotateAt = NOW + 55 * 60_000L;

    fixture.controller.tick(pinggyRotateAt - 1L);
    assertEquals(List.of(), sent);
    fixture.controller.tick(pinggyRotateAt);
    assertEquals(1, sent.size());
    assertEquals("supervise", JsonObject.parse(sent.get(0)).requireString("command"));
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    AgentCommandChannel channel = new AgentCommandChannel(endpoints);
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    registry.register(new CloudflaredRunner());
    registry.register(PinggyRunner.http(() -> NOW));
    ProviderSelector selector =
        new ProviderSelector(registry, ProviderQuota.allAvailable(), new SqliteAuditDao(database));
    long[] now = {NOW};
    LeaseController controller =
        new LeaseController(
            channel,
            selector,
            LeaseProviderCatalog.builtIn(),
            () -> now[0],
            LEASE_MILLIS,
            COMMAND_TIMEOUT_MILLIS);
    return new Fixture(channel, controller);
  }

  private static AgentManifest manifest() {
    return new AgentManifest(
        SERVICE,
        TunnelOwner.SUPERVISED,
        List.of(TunnelProvider.CLOUDFLARE_QUICK),
        Map.of(),
        "http://127.0.0.1:7681");
  }

  private static LeaseIssued issued(String leaseId, long generation, long rotateBy) {
    return new LeaseIssued(new TunnelLease(leaseId, generation, rotateBy));
  }

  private static Endpoint endpoint(long generation, String address) {
    return new Endpoint(
        SERVICE,
        GADGET,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        generation,
        NOW + 1_000L,
        EXPIRES_AT,
        EndpointHealth.UNKNOWN,
        NOW + LEASE_MILLIS,
        Optional.empty(),
        List.of());
  }

  private static final class Fixture {
    final AgentCommandChannel channel;
    final LeaseController controller;

    Fixture(AgentCommandChannel channel, LeaseController controller) {
      this.channel = channel;
      this.controller = controller;
    }

    List<String> connect(String gadget) {
      List<String> sent = new ArrayList<>();
      channel.connect(gadget, sent::add);
      return sent;
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertThrows(Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but got " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
