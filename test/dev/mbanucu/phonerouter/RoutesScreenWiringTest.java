package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Wiring test: Routes renders clickable tiles only from shared state, detail shows candidates and
 * health, the editor groups fields under Basics/Tunnel/Handover/Access and confirms deletes.
 */
public final class RoutesScreenWiringTest {
  public static void main(String[] args) throws IOException {
    mainActivityHostsRoutesPanelRefreshedFromSharedState();
    listUsesClickableTilesWithoutRowButtons();
    detailShowsCandidatesHealthEditAndActions();
    editorGroupsBasicsTunnelHandoverAccessAndConfirmsDelete();
    presetsOnlyFillTheCreateFormAndNeverSeed();
    System.out.println("PASS RoutesScreenWiringTest");
  }

  private static void mainActivityHostsRoutesPanelRefreshedFromSharedState() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String routes = methodBody(activity, "private View buildRoutesScreen()");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");

    assertContains(activity, "new RouteEditorViewModel(registryDatabase.routes())");
    assertContains(activity, "new RoutesPanel(");
    assertContains(routes, "routesPanel");
    assertNotContains(routes, "servicesView");
    assertContains(refresh, "routesPanel.refresh(snapshot, now)");
    assertContains(activity, "RouterService.observeChanges(");
    assertContains(activity, "onSaveInstanceState");

    String panel = read("app/src/dev/mbanucu/phonerouter/RoutesPanel.java");
    assertContains(panel, "void showDetail(String routeName)");
    assertContains(panel, "void showCreate()");
    assertContains(panel, "navigation.showDetail(routeName)");
    assertContains(activity, "routesPanel.showDetail(");
    assertContains(activity, "routesPanel.showCreate()");
  }

  private static void listUsesClickableTilesWithoutRowButtons() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/RoutesPanel.java");
    String list = methodBody(panel, "private void renderList(long now)");

    assertContains(list, "viewModel.list(now)");
    assertContains(list, "tile.setOnClickListener(");
    assertNotContains(list, "\"Edit\"");
    assertNotContains(list, "\"Delete\"");
    assertNotContains(list, "AlertDialog");
    assertNotContains(list, "Rotate endpoint");
  }

  private static void detailShowsCandidatesHealthEditAndActions() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/RoutesPanel.java");
    String detail = methodBody(panel, "private void renderDetail(String name, long now)");

    assertContains(detail, "viewModel.detail(");
    assertContains(detail, "Resolution candidates");
    assertContains(detail, "Ranked best-first");
    assertContains(detail, "Current endpoint");
    assertContains(detail, "Generation");
    assertContains(detail, "Provider");
    assertContains(detail, "Upstream");
    assertContains(detail, "Endpoint expires");
    assertContains(detail, "Health");
    assertContains(detail, "\"Edit\"");
    assertContains(detail, "Rotate endpoint now");
    assertContains(detail, "Test resolve");
    assertContains(detail, "viewModel.resolvePreview(");
  }

  private static void editorGroupsBasicsTunnelHandoverAccessAndConfirmsDelete() throws IOException {
    String editor = read("app/src/dev/mbanucu/phonerouter/RouteEditorPanel.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/RoutesPanel.java");

    assertContains(editor, "\"Basics\"");
    assertContains(editor, "\"Tunnel\"");
    assertContains(editor, "\"Handover\"");
    assertContains(editor, "\"Access\"");
    assertContains(editor, "What clients ask for, and where it lands.");
    assertContains(editor, "Who provides the ephemeral endpoint.");
    assertContains(editor, "Who may resolve, and from where.");
    assertContains(editor, "viewModel.save(");
    assertContains(editor, "viewModel.delete(");
    assertContains(editor, "AlertDialog.Builder");
    assertContains(editor, "setPositiveButton(");
    assertContains(editor, "setNegativeButton(");
    assertContains(editor, "Save route");
    assertContains(editor, "Delete route...");
    assertNotContains(editor, "routes.create(");
    assertNotContains(editor.toLowerCase(Locale.ROOT), "bearer");
    assertContains(panel, "beginEdit(");
  }

  private static void presetsOnlyFillTheCreateFormAndNeverSeed() throws IOException {
    String editor = read("app/src/dev/mbanucu/phonerouter/RouteEditorPanel.java");
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String schema = read("app/src/dev/mbanucu/phonerouter/core/registry/RegistrySchema.java");

    assertContains(editor, "RouteTemplates.all()");
    assertContains(editor, "viewModel.applyTemplate(template)");
    assertContains(editor, "viewModel.editingName().isEmpty()");
    assertNotContains(editor.toLowerCase(Locale.ROOT), "routes.create(");
    assertNotContains(activity, "RouteTemplates");
    assertNotContains(schema.toUpperCase(Locale.ROOT), "INSERT INTO ROUTES");
  }

  private static String methodBody(String source, String signature) {
    int start = source.indexOf(signature);
    if (start < 0) {
      throw new AssertionError("missing method: " + signature);
    }
    int open = source.indexOf('{', start);
    if (open < 0) {
      throw new AssertionError("missing method body: " + signature);
    }
    int depth = 0;
    for (int index = open; index < source.length(); index++) {
      char current = source.charAt(index);
      if (current == '{') {
        depth++;
      } else if (current == '}') {
        depth--;
        if (depth == 0) {
          return source.substring(start, index + 1);
        }
      }
    }
    throw new AssertionError("unterminated method: " + signature);
  }

  private static String read(String path) throws IOException {
    return Files.readString(Path.of(path));
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }
}
