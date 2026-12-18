package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.OwnershipConflictException;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.StaleGenerationException;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for re-registering endpoints on reconnect without rotating generations. */
public final class ReconnectReconcilerTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-reconnect-test");
    try {
      keepsGenerationWhenEndpointIsUnchanged(directory.resolve("unchanged.db"));
      keepsGenerationsAcrossServicesWithoutMassRotation(directory.resolve("no-mass-rotation.db"));
      rotatesOnlyTheChangedService(directory.resolve("changed.db"));
      rejectsStaleGeneration(directory.resolve("stale.db"));
      rejectsOwnershipConflictAtSameGeneration(directory.resolve("conflict.db"));
      adoptsHigherClaimedGeneration(directory.resolve("higher.db"));
      adoptsClaimedGenerationForUnknownService(directory.resolve("unknown.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS ReconnectReconcilerTest");
  }

  private static void keepsGenerationWhenEndpointIsUnchanged(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register("herdr", "https://one.example", 1L);
    List<AuditEntry> auditBefore = fixture.audit();

    ReconcileOutcome outcome =
        fixture.reconciler.reconcile(message("herdr", "https://one.example"), agent(1L));

    Endpoint kept = assertKept(outcome);
    assertEquals(1L, kept.generation());
    assertEquals("https://one.example", kept.endpoint());
    assertEquals(Optional.of(kept), fixture.endpoints.findByService("herdr"));
    assertEquals(auditBefore, fixture.audit());
  }

  private static void keepsGenerationsAcrossServicesWithoutMassRotation(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register("herdr", "https://one.example", 1L);
    fixture.register("herdr", "https://two.example", 2L);
    fixture.register("notes", "https://notes.example", 1L);
    List<AuditEntry> auditBefore = fixture.audit();

    Endpoint herdr =
        assertKept(
            fixture.reconciler.reconcile(message("herdr", "https://two.example"), agent(2L)));
    Endpoint notes =
        assertKept(
            fixture.reconciler.reconcile(message("notes", "https://notes.example"), agent(1L)));

    assertEquals(2L, herdr.generation());
    assertEquals(1L, notes.generation());
    assertEquals(2L, fixture.storedGeneration("herdr"));
    assertEquals(1L, fixture.storedGeneration("notes"));
    assertEquals(auditBefore, fixture.audit());
  }

  private static void rotatesOnlyTheChangedService(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register("herdr", "https://one.example", 1L);
    fixture.register("herdr", "https://two.example", 2L);
    fixture.register("notes", "https://notes.example", 1L);

    Endpoint herdr =
        assertRotated(
            fixture.reconciler.reconcile(message("herdr", "https://three.example"), agent(2L)));
    Endpoint notes =
        assertKept(
            fixture.reconciler.reconcile(message("notes", "https://notes.example"), agent(1L)));

    assertEquals(3L, herdr.generation());
    assertEquals("https://three.example", herdr.endpoint());
    assertEquals(1L, notes.generation());
    assertEquals(Optional.of(herdr), fixture.endpoints.findByService("herdr"));
    assertEquals(Optional.of(notes), fixture.endpoints.findByService("notes"));
    AuditEntry lastAudit = fixture.audit().get(fixture.audit().size() - 1);
    assertEquals(AuditAction.REGISTER, lastAudit.action());
    assertEquals("herdr", lastAudit.service());
    assertEquals(3L, lastAudit.generation());
  }

  private static void rejectsStaleGeneration(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register("herdr", "https://one.example", 1L);
    Endpoint current = fixture.register("herdr", "https://two.example", 2L);
    List<AuditEntry> auditBefore = fixture.audit();

    StaleGenerationException error =
        assertThrows(
            StaleGenerationException.class,
            () ->
                fixture.reconciler.reconcile(
                    message("herdr", "https://stale.example"), agent(1L)));

    assertContains("stale generation 1", error.getMessage());
    assertContains("current generation 2", error.getMessage());
    assertEquals(Optional.of(current), fixture.endpoints.findByService("herdr"));
    assertEquals(auditBefore, fixture.audit());
  }

  private static void rejectsOwnershipConflictAtSameGeneration(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register("herdr", "https://one.example", 1L);
    Endpoint current = fixture.register("herdr", "https://two.example", 2L);

    OwnershipConflictException error =
        assertThrows(
            OwnershipConflictException.class,
            () ->
                fixture.reconciler.reconcile(
                    message("herdr", "https://other.example"),
                    new AdmittedAgent(
                        "other-agent",
                        TunnelOwner.SUPERVISED,
                        new TunnelLease("lease-other", 2L, NOW + 900_000L))));

    assertContains("owned by laptop-agent", error.getMessage());
    assertContains("other-agent", error.getMessage());
    assertEquals(Optional.of(current), fixture.endpoints.findByService("herdr"));
  }

  private static void adoptsHigherClaimedGeneration(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register("herdr", "https://one.example", 1L);
    fixture.register("herdr", "https://two.example", 2L);

    Endpoint adopted =
        assertAdopted(
            fixture.reconciler.reconcile(message("herdr", "https://five.example"), agent(5L)));

    assertEquals(5L, adopted.generation());
    assertEquals("https://five.example", adopted.endpoint());
    assertEquals(Optional.of(adopted), fixture.endpoints.findByService("herdr"));
    AuditEntry lastAudit = fixture.audit().get(fixture.audit().size() - 1);
    assertEquals(AuditAction.REGISTER, lastAudit.action());
    assertEquals(5L, lastAudit.generation());
  }

  private static void adoptsClaimedGenerationForUnknownService(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    Endpoint adopted =
        assertAdopted(
            fixture.reconciler.reconcile(message("herdr", "https://new.example"), agent(4L)));

    assertEquals(4L, adopted.generation());
    assertEquals(Optional.of(adopted), fixture.endpoints.findByService("herdr"));
  }

  private static RegisterEndpointMessage message(String service, String endpoint) {
    return new RegisterEndpointMessage(
        service,
        TunnelProvider.CLOUDFLARE_QUICK,
        endpoint,
        EXPIRES_AT,
        List.of(
            new Candidate(
                CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT)));
  }

  private static AdmittedAgent agent(long generation) {
    return new AdmittedAgent(
        "laptop-agent",
        TunnelOwner.SUPERVISED,
        new TunnelLease("lease-" + generation, generation, NOW + 900_000L));
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return new Fixture(database);
  }

  private static final class Fixture {
    private final SqliteCliDatabase database;
    private final SqliteEndpointDao endpoints;
    private final EndpointRegistrar registrar;
    private final ReconnectReconciler reconciler;

    private Fixture(SqliteCliDatabase database) {
      this.database = database;
      this.endpoints = new SqliteEndpointDao(database);
      this.registrar = new EndpointRegistrar(endpoints, () -> NOW);
      this.reconciler = new ReconnectReconciler(endpoints, () -> NOW);
    }

    private Endpoint register(String service, String endpoint, long generation) {
      return registrar.register(message(service, endpoint), agent(generation));
    }

    private long storedGeneration(String service) {
      return endpoints.findByService(service).orElseThrow().generation();
    }

    private List<AuditEntry> audit() {
      return new SqliteAuditDao(database).findAll();
    }
  }

  private static Endpoint assertKept(ReconcileOutcome outcome) {
    if (!(outcome instanceof EndpointKept kept)) {
      throw new AssertionError("expected kept endpoint but got " + outcome);
    }
    return kept.endpoint();
  }

  private static Endpoint assertRotated(ReconcileOutcome outcome) {
    if (!(outcome instanceof EndpointRotated rotated)) {
      throw new AssertionError("expected rotated endpoint but got " + outcome);
    }
    return rotated.endpoint();
  }

  private static Endpoint assertAdopted(ReconcileOutcome outcome) {
    if (!(outcome instanceof EndpointAdopted adopted)) {
      throw new AssertionError("expected adopted endpoint but got " + outcome);
    }
    return adopted.endpoint();
  }

  private static void deleteRecursively(Path directory) throws IOException {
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

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
