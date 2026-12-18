package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for gadget persistence, listing and token replacement. */
public final class SqliteGadgetDaoTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-gadget-dao-test");
    try {
      listsGadgetsSortedByNameWithoutExposingHashes(directory.resolve("list.db"));
      saveUpdatesExistingGadgetToken(directory.resolve("save.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS SqliteGadgetDaoTest");
  }

  private static void listsGadgetsSortedByNameWithoutExposingHashes(Path databaseFile) {
    SqliteGadgetDao gadgets = gadgets(databaseFile);
    GadgetTokenToken token = GadgetTokenToken.generate();
    gadgets.create(new Gadget("zeta-agent", Provider.NIXOS, Optional.of(token.hash())));
    gadgets.create(new Gadget("alpha-agent", Provider.TERMUX, Optional.empty()));

    List<Gadget> stored = gadgets.findAll();

    assertEquals(List.of("alpha-agent", "zeta-agent"), stored.stream().map(Gadget::name).toList());
    assertEquals(Optional.empty(), stored.get(0).tokenHash());
    assertEquals(Optional.of(token.hash()), stored.get(1).tokenHash());
  }

  private static void saveUpdatesExistingGadgetToken(Path databaseFile) {
    SqliteGadgetDao gadgets = gadgets(databaseFile);
    gadgets.create(
        new Gadget("laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.hash("old-token"))));
    String replacementHash = GadgetToken.hash("new-token");

    gadgets.save(new Gadget("laptop-agent", Provider.TERMUX, Optional.of(replacementHash)));

    Gadget stored = gadgets.findByName("laptop-agent").orElseThrow();
    assertEquals(Provider.TERMUX, stored.provider());
    assertEquals(Optional.of(replacementHash), stored.tokenHash());
  }

  private static SqliteGadgetDao gadgets(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return new SqliteGadgetDao(database);
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  /** Holds a generated token's hash so the test never stores the raw token. */
  private record GadgetTokenToken(String hash) {
    static GadgetTokenToken generate() {
      return new GadgetTokenToken(GadgetToken.generate().tokenHash());
    }
  }
}
