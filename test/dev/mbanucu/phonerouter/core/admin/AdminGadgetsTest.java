package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the admin gadget revoke endpoint delegated to the shared token service. */
public final class AdminGadgetsTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-admin-gadgets-test");
    try {
      revokeDelegatesAndHidesHash(directory.resolve("revoke.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AdminGadgetsTest");
  }

  private static void revokeDelegatesAndHidesHash(Path databaseFile) throws Exception {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
    gadgets.create(
        new Gadget(
            "laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.generate().tokenHash())));
    List<String> notified = new ArrayList<>();
    AdminGadgets handler = new AdminGadgets(database, event -> {}, notified::add);

    Response response =
        handler.handle(
            new Request("POST", "/_admin/gadgets/laptop-agent/revoke", Map.of(), new byte[0]));

    assertEquals(200, response.status());
    assertEquals(List.of("laptop-agent"), notified);
    String body = new String(response.body(), StandardCharsets.UTF_8);
    assertEquals(true, body.contains("\"name\":\"laptop-agent\""));
    assertEquals(false, body.contains("tokenHash"));
    assertEquals(Optional.empty(), gadgets.findByName("laptop-agent").orElseThrow().tokenHash());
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
}
