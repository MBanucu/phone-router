package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Scenario for scripts/verify-reconnect.sh: reconnect re-registers keep generations sane. */
public final class ReconnectVerify {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  public static void main(String[] args) throws Exception {
    Path databaseFile = Files.createTempFile("phone-router-reconnect-verify", ".db");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
      EndpointRegistrar registrar = new EndpointRegistrar(endpoints, () -> NOW);
      ReconnectReconciler reconciler = new ReconnectReconciler(endpoints, () -> NOW);

      registrar.register(message("herdr", "https://one.example"), agent("herdr", 1L));
      registrar.register(message("herdr", "https://two.example"), agent("herdr", 2L));
      registrar.register(message("notes", "https://notes.example"), agent("notes", 1L));
      System.out.println(
          "connect: herdr="
              + generationOf(endpoints, "herdr")
              + " notes="
              + generationOf(endpoints, "notes"));

      reconciler.reconcile(message("herdr", "https://two.example"), agent("herdr", 2L));
      reconciler.reconcile(message("notes", "https://notes.example"), agent("notes", 1L));
      long herdr = generationOf(endpoints, "herdr");
      long notes = generationOf(endpoints, "notes");
      System.out.println("reconnect: herdr=" + herdr + " notes=" + notes);

      assertGeneration("herdr", 2L, herdr);
      assertGeneration("notes", 1L, notes);
      System.out.println("PASS verify-reconnect");
    } finally {
      Files.deleteIfExists(databaseFile);
    }
  }

  private static long generationOf(SqliteEndpointDao endpoints, String service) {
    Endpoint endpoint = endpoints.findByService(service).orElseThrow();
    return endpoint.generation();
  }

  private static void assertGeneration(String service, long expected, long actual) {
    if (expected != actual) {
      throw new AssertionError(
          "service " + service + ": expected generation " + expected + " but got " + actual);
    }
  }

  private static RegisterEndpointMessage message(String service, String endpoint) {
    return new RegisterEndpointMessage(
        service,
        TunnelProvider.CLOUDFLARE_QUICK,
        endpoint,
        EXPIRES_AT,
        List.of(new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT)));
  }

  private static AdmittedAgent agent(String service, long generation) {
    return new AdmittedAgent(
        "laptop-agent",
        TunnelOwner.SUPERVISED,
        new TunnelLease(service + "-lease", generation, NOW + 900_000L));
  }
}
