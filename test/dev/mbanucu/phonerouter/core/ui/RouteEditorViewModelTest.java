package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for the route editor view model persisted through SqliteRouteDao. */
public final class RouteEditorViewModelTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-route-editor-test");
    try {
      freshDatabaseStartsWithoutSeededRoutes(directory.resolve("fresh.db"));
      presetsFillTheFormOnlyUntilSave(directory.resolve("presets.db"));
      savePersistsValidRouteAndListsIt(directory.resolve("save.db"));
      invalidSaveFailsClosedWithoutWriting(directory.resolve("invalid.db"));
      duplicateNameIsRejectedWithoutOverwrite(directory.resolve("duplicate-name.db"));
      duplicatePublicPathIsRejected(directory.resolve("duplicate-path.db"));
      editUpdatesThePersistedRoute(directory.resolve("edit.db"));
      editRejectsNameMismatch(directory.resolve("edit-mismatch.db"));
      editMissingRouteFailsClosed(directory.resolve("edit-missing.db"));
      deleteRemovesPersistedRoute(directory.resolve("delete.db"));
      deleteMissingRouteFailsClosed(directory.resolve("delete-missing.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS RouteEditorViewModelTest");
  }

  private static void freshDatabaseStartsWithoutSeededRoutes(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);

    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);

    assertEquals(List.of(), viewModel.listedRoutes());
    assertEquals(Optional.empty(), viewModel.editingName());
    assertEquals(List.of(), fixture.routes.findAll());
    assertEquals(5, RouteTemplates.all().size());
  }

  private static void presetsFillTheFormOnlyUntilSave(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);

    for (RouteTemplate template : RouteTemplates.all()) {
      viewModel.applyTemplate(template);

      assertEquals(template.form(), viewModel.form());
      assertEquals(Optional.empty(), viewModel.editingName());
      assertEquals(List.of(), viewModel.errors());
      assertEquals(List.of(), viewModel.listedRoutes());
      assertEquals(List.of(), fixture.routes.findAll());
    }
  }

  private static void savePersistsValidRouteAndListsIt(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);

    List<String> errors = viewModel.save(validForm());

    assertEquals(List.of(), errors);
    Route stored = fixture.routes.findByName("herdr").orElseThrow();
    assertEquals("herdr", stored.name());
    assertEquals(Provider.NIXOS, stored.provider());
    assertEquals("http://127.0.0.1:7681", stored.upstream());
    assertEquals(List.of(stored), viewModel.listedRoutes());
    assertEquals(Optional.of("herdr"), viewModel.editingName());
    assertEquals(List.of(), viewModel.errors());
  }

  private static void invalidSaveFailsClosedWithoutWriting(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);
    RouteForm invalid = form("bad", "not-a-path", "javascript:alert(1)");

    List<String> errors = viewModel.save(invalid);

    assertEquals(true, !errors.isEmpty());
    assertContains("publicPath", errors.toString());
    assertContains("upstream", errors.toString());
    assertEquals(errors, viewModel.errors());
    assertEquals(List.of(), fixture.routes.findAll());
    assertEquals(List.of(), viewModel.listedRoutes());
  }

  private static void duplicateNameIsRejectedWithoutOverwrite(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);
    assertEquals(List.of(), viewModel.save(validForm()));
    viewModel.beginCreate();

    List<String> errors = viewModel.save(form("herdr", "/other", "http://127.0.0.1:7682"));

    assertContains("already exists", errors.toString());
    assertEquals("/herdr", fixture.routes.findByName("herdr").orElseThrow().publicPath());
    assertEquals(Optional.empty(), fixture.routes.findByName("other"));
  }

  private static void duplicatePublicPathIsRejected(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);
    assertEquals(List.of(), viewModel.save(validForm()));
    viewModel.beginCreate();

    List<String> errors = viewModel.save(form("other", "/herdr", "http://127.0.0.1:7682"));

    assertContains("publicPath", errors.toString());
    assertEquals(Optional.empty(), fixture.routes.findByName("other"));
  }

  private static void editUpdatesThePersistedRoute(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);
    assertEquals(List.of(), viewModel.save(validForm()));

    viewModel.beginEdit("herdr");
    RouteForm paused =
        new RouteForm(
            "herdr",
            "nixos",
            "website",
            "/herdr",
            "http://127.0.0.1:7682",
            "per-service-token",
            "paused",
            "bore",
            "directory",
            "service",
            "pull-only",
            "overlap-timer",
            "local-only",
            "maintenance");
    List<String> errors = viewModel.save(paused);

    assertEquals(List.of(), errors);
    Route stored = fixture.routes.findByName("herdr").orElseThrow();
    assertEquals(RouteStatus.PAUSED, stored.status());
    assertEquals("http://127.0.0.1:7682", stored.upstream());
    assertEquals("maintenance", stored.notes());
    assertEquals(List.of(stored), viewModel.listedRoutes());
  }

  private static void editRejectsNameMismatch(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);
    assertEquals(List.of(), viewModel.save(validForm()));
    viewModel.beginEdit("herdr");

    List<String> errors = viewModel.save(form("other", "/herdr", "http://127.0.0.1:7682"));

    assertContains("match path", errors.toString());
    assertEquals(Optional.empty(), fixture.routes.findByName("other"));
    assertEquals(
        "http://127.0.0.1:7681", fixture.routes.findByName("herdr").orElseThrow().upstream());
  }

  private static void editMissingRouteFailsClosed(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);
    RouteForm before = viewModel.form();

    viewModel.beginEdit("missing");

    assertContains("not found", viewModel.errors().toString());
    assertEquals(before, viewModel.form());
    assertEquals(Optional.empty(), viewModel.editingName());
  }

  private static void deleteRemovesPersistedRoute(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);
    assertEquals(List.of(), viewModel.save(validForm()));

    List<String> errors = viewModel.delete("herdr");

    assertEquals(List.of(), errors);
    assertEquals(List.of(), fixture.routes.findAll());
    assertEquals(List.of(), viewModel.listedRoutes());
    assertEquals(Optional.empty(), viewModel.editingName());
  }

  private static void deleteMissingRouteFailsClosed(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    RouteEditorViewModel viewModel = new RouteEditorViewModel(fixture.routes);

    List<String> errors = viewModel.delete("missing");

    assertContains("not found", errors.toString());
    assertContains("not found", viewModel.errors().toString());
  }

  private static RouteForm validForm() {
    return form("herdr", "/herdr", "http://127.0.0.1:7681");
  }

  private static RouteForm form(String name, String publicPath, String upstream) {
    return new RouteForm(
        name,
        "nixos",
        "website",
        publicPath,
        upstream,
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

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static final class Fixture {
    private final SqliteRouteDao routes;

    private Fixture(SqliteRouteDao routes) {
      this.routes = routes;
    }

    private static Fixture open(Path databaseFile) {
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      return new Fixture(new SqliteRouteDao(database));
    }
  }
}
