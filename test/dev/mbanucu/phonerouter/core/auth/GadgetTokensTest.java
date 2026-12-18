package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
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

/** JVM tests for creating, listing and revoking gadget tokens through the shared service. */
public final class GadgetTokensTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-gadget-tokens-test");
    try {
      issuesTokenOnceAndStoresOnlyHash(directory.resolve("issue.db"));
      reinstallingTokenRevokesOldOwnerBeforeReplacingHash(directory.resolve("reissue.db"));
      listsSummariesSortedWithoutTokenHashes(directory.resolve("list.db"));
      revokesTokenAndWithdrawsEndpoints(directory.resolve("revoke.db"));
      issueAndRevokeAuditRequestedActor(directory.resolve("audit.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS GadgetTokensTest");
  }

  private static void issuesTokenOnceAndStoresOnlyHash(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);

    IssuedGadgetToken issued = fixture.tokens.issue("laptop-agent", Provider.NIXOS);

    assertEquals("laptop-agent", issued.gadgetName());
    assertEquals(Provider.NIXOS, issued.provider());
    assertTrue(issued.token() != null && !issued.token().isBlank(), "token must be shown");
    assertEquals(Optional.of(GadgetToken.hash(issued.token())), fixture.storedHash("laptop-agent"));
    assertTrue(
        !issued.token().equals(fixture.storedHash("laptop-agent").orElseThrow()),
        "only hash stored");
    assertTrue(!issued.toString().contains(issued.token()), "toString must redact the token");
  }

  private static void reinstallingTokenRevokesOldOwnerBeforeReplacingHash(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    List<String> revokedHashes = new ArrayList<>();
    GadgetTokens tokens =
        new GadgetTokens(
            fixture.database,
            event -> {},
            gadget ->
                fixture
                    .gadgets
                    .findByName(gadget)
                    .flatMap(Gadget::tokenHash)
                    .ifPresent(revokedHashes::add));
    IssuedGadgetToken first = tokens.issue("laptop-agent", Provider.NIXOS);

    IssuedGadgetToken second = tokens.issue("laptop-agent", Provider.TERMUX);

    assertEquals(List.of(GadgetToken.hash(first.token())), revokedHashes);
    assertTrue(!first.token().equals(second.token()), "reissue must generate a fresh token");
    assertEquals(Optional.of(GadgetToken.hash(second.token())), fixture.storedHash("laptop-agent"));
    assertEquals(
        Optional.empty(), fixture.gadgets.findByTokenHash(GadgetToken.hash(first.token())));
  }

  private static void listsSummariesSortedWithoutTokenHashes(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    IssuedGadgetToken zeta = fixture.tokens.issue("zeta-agent", Provider.NIXOS);
    IssuedGadgetToken alpha = fixture.tokens.issue("alpha-agent", Provider.TERMUX);
    fixture.tokens.revoke("zeta-agent");

    List<GadgetSummary> summaries = fixture.tokens.list();

    assertEquals(
        List.of("alpha-agent", "zeta-agent"), summaries.stream().map(GadgetSummary::name).toList());
    assertEquals(true, summaries.get(0).tokenActive());
    assertEquals(
        Optional.of(GadgetToken.displayId(GadgetToken.hash(alpha.token()))),
        summaries.get(0).tokenId());
    assertTrue(
        !summaries.get(0).tokenId().orElseThrow().equals(GadgetToken.hash(alpha.token())),
        "token id must be masked");
    assertEquals(false, summaries.get(1).tokenActive());
    assertEquals(Optional.empty(), summaries.get(1).tokenId());
  }

  private static void revokesTokenAndWithdrawsEndpoints(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    IssuedGadgetToken issued = fixture.tokens.issue("laptop-agent", Provider.NIXOS);
    new SqliteEndpointDao(fixture.database).flip(endpoint("laptop-agent"));

    Optional<Gadget> revoked = fixture.tokens.revoke("laptop-agent");

    assertEquals(true, revoked.isPresent());
    assertEquals(Optional.empty(), fixture.storedHash("laptop-agent"));
    assertEquals(Optional.empty(), new SqliteEndpointDao(fixture.database).findByService("herdr"));
    assertEquals(
        Optional.empty(), fixture.gadgets.findByTokenHash(GadgetToken.hash(issued.token())));
  }

  private static void issueAndRevokeAuditRequestedActor(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    SqliteAuditDao auditLog = new SqliteAuditDao(fixture.database);

    fixture.tokens.issue("laptop-agent", Provider.NIXOS, "adb");
    List<AuditEntry> afterIssue = auditLog.findAll();
    AuditEntry created = afterIssue.get(afterIssue.size() - 1);
    assertEquals(AuditAction.CREATE_GADGET, created.action());
    assertEquals("laptop-agent", created.service());
    assertEquals("adb", created.actor());

    fixture.tokens.revoke("laptop-agent", "adb");
    List<AuditEntry> afterRevoke = auditLog.findAll();
    AuditEntry revoked = afterRevoke.get(afterRevoke.size() - 1);
    assertEquals(AuditAction.REVOKE, revoked.action());
    assertEquals("laptop-agent", revoked.service());
    assertEquals("adb", revoked.actor());
  }

  private static Endpoint endpoint(String gadget) {
    return new Endpoint(
        "herdr",
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        1_700_000_000_000L,
        1_700_000_300_000L,
        EndpointHealth.HEALTHY,
        1_700_000_100_000L,
        Optional.empty(),
        List.of());
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final SqliteGadgetDao gadgets;
    final GadgetTokens tokens;

    Fixture(SqliteCliDatabase database) {
      this.database = database;
      this.gadgets = new SqliteGadgetDao(database);
      this.tokens = new GadgetTokens(database);
    }

    static Fixture open(Path databaseFile) {
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      return new Fixture(database);
    }

    Optional<String> storedHash(String gadget) {
      return gadgets.findByName(gadget).flatMap(Gadget::tokenHash);
    }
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
