package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Wiring test: route editor changes persist and appear on the next catalog snapshot. */
public final class RouteEditorWiringTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-route-editor-wiring-test");
    try {
      savedEditedAndDeletedRoutesReachTheNextCatalogSnapshot(directory.resolve("ticks.db"));
      templatesStayOutOfTheCatalogAndDatabase(directory.resolve("templates.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS RouteEditorWiringTest");
  }

  private static void savedEditedAndDeletedRoutesReachTheNextCatalogSnapshot(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);
    assertEquals(List.of(), fixture.catalog.snapshot().entries());

    assertEquals(List.of(), viewModel.save(validForm()));
    ServiceListSnapshot added = fixture.catalog.snapshot();
    assertEquals(1, added.entries().size());
    assertEquals("herdr", added.entries().get(0).name());
    assertEquals(ShortcutMode.AUTO, added.entries().get(0).shortcutMode());

    viewModel.beginEdit("herdr");
    RouteForm never =
        new RouteForm(
            "herdr",
            "nixos",
            "website",
            "/herdr",
            "http://127.0.0.1:7681",
            "gateway-login",
            "active",
            "cloudflare-quick",
            "redirect",
            "supervised",
            "push-pull",
            "ack-barrier",
            "never",
            "via ttyd");
    assertEquals(List.of(), viewModel.save(never));
    ServiceListSnapshot edited = fixture.catalog.snapshot();
    assertEquals(ShortcutMode.NEVER, edited.entries().get(0).shortcutMode());

    assertEquals(List.of(), viewModel.delete("herdr"));
    assertEquals(List.of(), fixture.catalog.snapshot().entries());
  }

  private static void templatesStayOutOfTheCatalogAndDatabase(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);

    for (RouteTemplate template : RouteTemplates.all()) {
      viewModel.applyTemplate(template);

      assertEquals(List.of(), fixture.routes.findAll());
      assertEquals(List.of(), fixture.catalog.snapshot().entries());
    }
  }

  private static RouteForm validForm() {
    return new RouteForm(
        "herdr",
        "nixos",
        "website",
        "/herdr",
        "http://127.0.0.1:7681",
        "gateway-login",
        "active",
        "cloudflare-quick",
        "redirect",
        "supervised",
        "push-pull",
        "ack-barrier",
        "auto",
        "via ttyd");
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

  private static final class Fixture {
    private final SqliteRouteDao routes;
    private final ServiceCatalog catalog;

    private Fixture(SqliteRouteDao routes, ServiceCatalog catalog) {
      this.routes = routes;
      this.catalog = catalog;
    }

    private static Fixture open(Path databaseFile) {
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      SqliteRouteDao routes = new SqliteRouteDao(database);
      return new Fixture(routes, new ServiceCatalog(routes, new SqliteEndpointDao(database)));
    }
  }
}
