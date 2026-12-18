package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Wiring test: RouterService publishes quota snapshots; MainActivity hosts quota and audit UI. */
public final class AuditUiWiringTest {
  public static void main(String[] args) throws IOException {
    routerServicePublishesQuotaSnapshotOnTickAndClearsOnStop();
    mainActivityPollsQuotaAndHostsAuditPanel();
    auditPanelPagesAndExportsViaShareAndFile();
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

  private static void mainActivityPollsQuotaAndHostsAuditPanel() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));

    assertContains(source, "ProviderQuotaViewModel");
    assertContains(source, "quotaViewModel.replace(snapshot.quota());");
    assertContains(source, "quotaView.setText(");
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
    assertContains(refreshUi, "quotaViewModel.replace(snapshot.quota());");
    assertContains(refreshUi, "quotaView.setText(quotaViewModel.view());");
    String showMessage =
        source.substring(
            source.indexOf("private void showMessage(String message)"),
            source.indexOf("protected void onResume()"));
    assertNotContains(showMessage, "quotaView.setText(");
  }

  private static void auditPanelPagesAndExportsViaShareAndFile() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/AuditLogPanel.java"));

    assertContains(source, "viewModel.nextPage()");
    assertContains(source, "viewModel.previousPage()");
    assertContains(source, "viewModel.exportText()");
    assertContains(source, "Intent.ACTION_SEND");
    assertContains(source, "Intent.EXTRA_TEXT");
    assertContains(source, "Intent.createChooser");
    assertContains(source, "Files.writeString(");
    assertContains(source, "AuditLogViewModel.EXPORT_FILE_NAME");
    assertNotContains(source.toLowerCase(Locale.ROOT), "token");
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
