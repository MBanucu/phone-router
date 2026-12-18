package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Wiring test: MainActivity hosts the DAO-backed route editor with presets and confirm delete. */
public final class RouteUiWiringTest {
  public static void main(String[] args) throws IOException {
    mainActivityWiresTheRouteEditorAndClosesItsDatabase();
    routeEditorPanelFillsFormsSavesAndConfirmsDeletes();
    noDefaultRoutesAreSeededOnInstall();
    System.out.println("PASS RouteUiWiringTest");
  }

  private static void mainActivityWiresTheRouteEditorAndClosesItsDatabase() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));

    assertContains(source, "new RegistryDatabase(this)");
    assertContains(source, "new RouteEditorViewModel(registryDatabase.routes())");
    assertContains(source, "new RouteEditorPanel(this, routeEditorViewModel)");
    assertContains(source, "registryDatabase.close()");
    assertContains(source, "routeEditorViewModel.refresh()");
    assertContains(source, "routeEditorPanel.refresh()");
    assertNotContains(source.toLowerCase(Locale.ROOT), "token");
    assertNotContains(source, "routes.create(");
    assertNotContains(source, "RouteTemplates.all()");
  }

  private static void routeEditorPanelFillsFormsSavesAndConfirmsDeletes() throws IOException {
    String source =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouteEditorPanel.java"));

    assertContains(source, "RouteTemplates.all()");
    assertContains(source, "viewModel.applyTemplate(template)");
    assertContains(source, "viewModel.save(");
    assertContains(source, "viewModel.delete(");
    assertContains(source, "viewModel.beginEdit(");
    assertContains(source, "selectWire(");
    assertContains(source, "AlertDialog.Builder");
    assertContains(source, "setPositiveButton(");
    assertContains(source, "setNegativeButton(");
    assertContains(source, "refresh()");
    assertNotContains(source, "routes.create(");
    assertNotContains(source.toLowerCase(Locale.ROOT), "bearer");
  }

  private static void noDefaultRoutesAreSeededOnInstall() throws IOException {
    String schema =
        Files.readString(
            Path.of("app/src/dev/mbanucu/phonerouter/core/registry/RegistrySchema.java"));
    String routerService =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertNotContains(schema.toUpperCase(Locale.ROOT), "INSERT INTO ROUTES");
    assertNotContains(routerService, "RouteTemplates");
    assertNotContains(routerService, "routes.create(");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected source not to contain <" + forbidden + ">");
    }
  }
}
