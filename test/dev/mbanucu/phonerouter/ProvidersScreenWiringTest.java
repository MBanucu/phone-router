package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Wiring test: Providers renders clickable tiles only from shared state, detail holds quota/usage,
 * serving routes, health history and actions; Audit filters categories, tags actors and exports;
 * adb changes refresh both screens and adb status reports provider health/quota.
 */
public final class ProvidersScreenWiringTest {
  public static void main(String[] args) throws IOException {
    mainActivityHostsProvidersPanelRefreshedFromSharedState();
    providerListUsesClickableTilesWithoutButtons();
    providerDetailShowsOverviewQuotaServingHealthAndActions();
    auditPanelFiltersCategoriesShowsActorTagsAndExports();
    adbSyncRefreshesProvidersAuditAndStatus();
    System.out.println("PASS ProvidersScreenWiringTest");
  }

  private static void mainActivityHostsProvidersPanelRefreshedFromSharedState() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String providers = methodBody(activity, "private View buildProvidersScreen()");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");

    assertContains(activity, "new ProvidersPanel(");
    assertContains(providers, "providersPanel");
    assertContains(providers, "return providersPanel;");
    assertNotContains(providers, "createScreen(");
    assertNotContains(providers, "quotaView");
    assertContains(refresh, "providersPanel.refresh(snapshot, now)");
    assertContains(activity, "RouterService.observeChanges(");
    assertContains(activity, "ProviderAuditEntries.filter(");
    assertContains(activity, "registryDatabase.auditLog().findAll()");
    assertContains(activity, "selectScreen(AppScreen.ROUTES)");
    assertContains(activity, "copyToClipboard(");
  }

  private static void providerListUsesClickableTilesWithoutButtons() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/ProvidersPanel.java");
    String list = methodBody(panel, "private void renderList()");

    assertContains(list, "viewModel.list()");
    assertContains(list, "tile.setOnClickListener(");
    assertContains(list, "navigation.showDetail(");
    assertContains(list, "Tiles are navigation only");
    assertNotContains(list, "AppTheme.button(");
    assertNotContains(list, "AlertDialog");
    assertNotContains(list, "\"Copy");
    assertNotContains(list, "\"Audit entries\"");
    assertNotContains(list, "\"View routes\"");
  }

  private static void providerDetailShowsOverviewQuotaServingHealthAndActions() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/ProvidersPanel.java");
    String detail = methodBody(panel, "private void renderDetail(String provider)");

    assertContains(detail, "viewModel.detail(");
    assertContains(detail, "\"Overview\"");
    assertContains(detail, "\"Quota & usage\"");
    assertContains(detail, "\"Serving now\"");
    assertContains(detail, "\"Health history & selection\"");
    assertContains(detail, "\"Configuration\"");
    assertContains(detail, "degradedNotice()");
    assertContains(detail, "\"Copy last hostname\"");
    assertContains(detail, "\"View routes\"");
    assertContains(detail, "\"Audit entries\"");
    assertContains(detail, "AlertDialog.Builder");
    assertContains(detail, "ProviderAuditEntries.render(");
    assertContains(detail, "actions.copyText(");
    assertContains(detail, "actions.openRoutes(");
    assertContains(detail, "actions.auditEntries(");
  }

  private static void auditPanelFiltersCategoriesShowsActorTagsAndExports() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/AuditLogPanel.java");
    String model = read("app/src/dev/mbanucu/phonerouter/core/ui/AuditLogViewModel.java");
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");

    assertContains(model, "public void setCategory(AuditCategory category)");
    assertContains(model, "AuditCategory");
    assertContains(panel, "AuditCategory.values()");
    assertContains(panel, "viewModel.setCategory(");
    assertContains(panel, "\"actor: \"");
    assertContains(panel, "\"Export\"");
    assertContains(panel, "\"Load older entries\"");
    assertContains(panel, "viewModel.nextPage()");
    assertContains(panel, "viewModel.exportText()");
    assertContains(panel, "Intent.ACTION_SEND");
    assertContains(panel, "Intent.EXTRA_TEXT");
    assertContains(panel, "Intent.createChooser");
    assertContains(panel, "Files.writeString(");
    assertContains(panel, "AuditLogViewModel.EXPORT_FILE_NAME");
    assertContains(activity, "new AuditLogPanel(this, auditLogViewModel)");
    assertContains(activity, "auditLogViewModel.refresh()");
    assertContains(activity, "auditLogPanel.refresh()");
  }

  private static void adbSyncRefreshesProvidersAuditAndStatus() throws IOException {
    String service = read("app/src/dev/mbanucu/phonerouter/RouterService.java");
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String provider = read("app/src/dev/mbanucu/phonerouter/ShellControlProvider.java");
    String control = read("app/src/dev/mbanucu/phonerouter/core/control/ShellControl.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/ProvidersPanel.java");
    String refresh = methodBody(panel, "void refresh(AppStateSnapshot snapshot, long now)");

    assertContains(service, "refreshGadgetPresence();");
    assertContains(service, "refreshProviderQuota();");
    assertContains(service, "STORE.updateQuota(catalog.snapshot())");
    assertContains(activity, "providersPanel.refresh(snapshot, now)");
    assertContains(activity, "RouterService.observeChanges(");
    assertContains(refresh, "viewModel.replace(snapshot, now)");
    assertContains(refresh, "navigation.page() == ProvidersNavigation.Page.LIST");
    assertContains(refresh, "navigation.page() == ProvidersNavigation.Page.DETAIL");
    assertContains(provider, "RouterService.appState().quota()");
    assertContains(provider, "RouterService.appState().ngrokQuota()");
    assertContains(control, "\"providers\"");
    assertContains(control, "\"ngrokQuota\"");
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
