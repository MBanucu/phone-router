package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: RouterService publishes quota snapshots; MainActivity hosts Providers/Audit UI. */
public final class AuditUiWiringTest {
  public static void main(String[] args) throws IOException {
    routerServicePublishesQuotaSnapshotOnTickAndClearsOnStop();
    mainActivityPollsQuotaAndHostsProvidersAndAuditPanels();
    auditPanelFiltersCategoriesAndExportsViaShareAndFile();
    System.out.println("PASS AuditUiWiringTest");
  }

  private static void routerServicePublishesQuotaSnapshotOnTickAndClearsOnStop()
      throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertContains(source, "new ProviderQuotaCatalog(");
    assertContains(source, "STORE.updateQuota(catalog.snapshot());");
    assertContains(source, "refreshProviderQuota();");
    assertContains(source, "public static AppStateSnapshot appState()");
    assertContains(source, "STORE.updateQuota(ProviderQuotaSnapshot.empty());");
    String rotationLoop = source.substring(source.indexOf("private void startRotationLoop()"));
    assertContains(rotationLoop, "refreshProviderQuota();");
  }

  private static void mainActivityPollsQuotaAndHostsProvidersAndAuditPanels() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));

    assertContains(source, "new ProvidersPanel(");
    assertContains(source, "providersPanel.refresh(snapshot, now)");
    assertContains(source, "new AuditLogViewModel(registryDatabase.auditLog())");
    assertContains(source, "new AuditLogPanel(this, auditLogViewModel)");
    assertContains(source, "auditLogViewModel.refresh()");
    assertContains(source, "auditLogPanel.refresh()");
    assertContains(source, "registryDatabase.close()");
    assertContains(source, "AppStateSnapshot snapshot");
    assertContains(source, "snapshot.tokensAvailable()");
    assertContains(source, "snapshot.tokens()");
    String refreshUi =
        source.substring(
            source.indexOf("private void refreshUi(AppStateSnapshot snapshot)"),
            source.indexOf("private static String renderBadge"));
    assertContains(refreshUi, "providersPanel.refresh(snapshot, now)");
    String showMessage =
        source.substring(
            source.indexOf("private void showMessage(String message)"),
            source.indexOf("protected void onResume()"));
    assertNotContains(showMessage, "providersPanel.refresh(");
  }

  private static void auditPanelFiltersCategoriesAndExportsViaShareAndFile() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/AuditLogPanel.java"));

    assertContains(source, "viewModel.nextPage()");
    assertContains(source, "viewModel.setCategory(");
    assertContains(source, "AuditCategory.values()");
    assertContains(source, "viewModel.exportText()");
    assertContains(source, "Intent.ACTION_SEND");
    assertContains(source, "Intent.EXTRA_TEXT");
    assertContains(source, "Intent.createChooser");
    assertContains(source, "Files.writeString(");
    assertContains(source, "AuditLogViewModel.EXPORT_FILE_NAME");
    assertNotContains(source, "Log.");
    assertNotContains(source, "System.out");
    assertNotContains(source, "System.err");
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
