package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Wiring test: the bottom navigation shell exposes six destinations with badges, the Status screen
 * renders health/domain/quota/confirmed kill switch/recent events/synced indicator, and the other
 * destinations host the existing sections without losing actions.
 */
public final class NavShellWiringTest {
  public static void main(String[] args) throws IOException {
    shellBuildsSixBottomNavigationDestinations();
    statusScreenRendersHealthDomainQuotaKillSwitchEventsAndSync();
    otherDestinationsHostExistingSectionsMovedAsIs();
    navigationSelectionMarksScreenSeenAndSwapsVisibleScreen();
    adbSyncRefreshesActiveScreenAndNavigationBadges();
    routerServiceCountsNgrokControlPlaneUsage();
    themeProvidesDarkStatusShell();
    System.out.println("PASS NavShellWiringTest");
  }

  private static void routerServiceCountsNgrokControlPlaneUsage() throws IOException {
    String service = read("app/src/dev/mbanucu/phonerouter/RouterService.java");

    assertContains(service, "new NgrokQuotaTracker(new NgrokUsageStore(this)");
    assertContains(service, "new NgrokQuotaMonitor(");
    assertContains(service, "STORE::updateNgrokQuota");
    assertContains(service, "new NgrokUsageListener(");
    assertContains(service, "new NgrokTrafficClassifier(this::configuredDirectoryDomain)");
    assertContains(service, "ngrokUsage");
    assertContains(service, "new HttpServer(");
    assertContains(service, "new LanDirectoryConfig(");
    assertContains(service, "refreshNgrokQuota();");
    assertContains(service, "monitor.updateLocal(tracker.flush())");
    assertContains(service, "ServerSettings.directoryDomainFromStoredValue");
    String rotationLoop = service.substring(service.indexOf("private void startRotationLoop()"));
    assertContains(rotationLoop, "refreshNgrokQuota();");
  }

  private static void shellBuildsSixBottomNavigationDestinations() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String navigation = read("app/src/dev/mbanucu/phonerouter/BottomNavigationBar.java");

    assertContains(activity, "new BottomNavigationBar(");
    assertContains(activity, "AppScreen.values()");
    assertContains(activity, "EnumMap<AppScreen, View>");
    assertContains(activity, "selectScreen(AppScreen screen)");
    assertContains(navigation, "AppScreen.values()");
    assertContains(navigation, "NavigationViewModel.tabLabel(");
    for (String label :
        new String[] {"Status", "Routes", "Gadgets", "Providers", "Audit", "Settings"}) {
      assertContains(activity, "AppScreen." + label.toUpperCase());
    }
  }

  private static void statusScreenRendersHealthDomainQuotaKillSwitchEventsAndSync()
      throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");

    assertContains(activity, "StatusViewModel");
    assertContains(activity, "statusHeadlineView");
    assertContains(activity, "syncedView");
    assertContains(activity, "statusQuotaView");
    assertContains(activity, "NgrokQuotaViewModel");
    assertContains(activity, "ngrokQuotaViewModel.replace(snapshot.ngrokQuota())");
    assertContains(activity, "statusQuotaView.setText(ngrokQuotaViewModel.view())");
    assertContains(activity, "requestMeter.setProgress(ngrokQuotaViewModel.requestPermille())");
    assertContains(activity, "byteMeter.setProgress(ngrokQuotaViewModel.bytePermille())");
    assertContains(activity, "tcpMeter.setProgress(ngrokQuotaViewModel.tcpPermille())");
    assertContains(activity, "createUsageMeter()");
    assertNotContains(activity, "quotaViewModel.summary()");
    String status = methodBody(activity, "private View buildStatusScreen()");
    assertNotContains(status, "quotaView");
    assertContains(activity, "attentionCard");
    assertContains(activity, "attentionView");
    assertContains(activity, "recentEventsView.setText(renderRecentEvents(snapshot))");
    assertContains(activity, "statusViewModel.view(snapshot, now)");
    assertContains(activity, "confirmKillSwitch()");
    assertContains(activity, "new AlertDialog.Builder(this)");
    assertContains(activity, "RouterService.kill(this, ChangeActor.UI)");
    assertContains(activity, "RouterService.reenable(this, ChangeActor.UI)");
  }

  private static void otherDestinationsHostExistingSectionsMovedAsIs() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String routes = methodBody(activity, "private View buildRoutesScreen()");
    String gadgets = methodBody(activity, "private View buildGadgetsScreen()");
    String providers = methodBody(activity, "private View buildProvidersScreen()");
    String audit = methodBody(activity, "private View buildAuditScreen()");
    String settings = methodBody(activity, "private View buildSettingsScreen()");

    assertContains(routes, "routesPanel");
    assertNotContains(routes, "servicesView");
    assertContains(gadgets, "tokensView");
    assertContains(gadgets, "gadgetNameInput");
    assertContains(gadgets, "providerSpinner");
    assertContains(gadgets, "createTokenButton");
    assertContains(gadgets, "revokeTokenButton");
    assertContains(gadgets, "copyGadgetTokenButton");
    assertContains(gadgets, "dismissTokenButton");
    assertContains(providers, "quotaView");
    assertContains(audit, "auditLogPanel");
    assertContains(settings, "batteryStatusView");
    assertContains(settings, "requestBatteryExemptionButton");
    assertContains(settings, "startButton");
    assertContains(settings, "stopButton");
    assertContains(settings, "rotateAllButton");
    assertContains(settings, "copyDirectoryTokenButton");
    assertContains(settings, "rotateDirectoryTokenButton");
    assertContains(settings, "domainInput");
    assertContains(settings, "saveDomainButton");
    assertContains(activity, "ServerSettings.directoryDomainFromStoredValue");
    assertContains(activity, "ServerSettings.DOMAIN_KEY");
  }

  private static void navigationSelectionMarksScreenSeenAndSwapsVisibleScreen() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String navigation = read("app/src/dev/mbanucu/phonerouter/BottomNavigationBar.java");
    String select = methodBody(activity, "private void selectScreen(AppScreen screen)");

    assertContains(select, "navigationViewModel.select(screen)");
    assertContains(select, "RouterService.markScreenSeen(screen)");
    assertContains(select, "showScreen(");
    assertContains(activity, "onSaveInstanceState");
    assertContains(navigation, "listener.onSelected(screen)");
  }

  private static void adbSyncRefreshesActiveScreenAndNavigationBadges() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");

    assertContains(refresh, "navigationBar.render(snapshot, screen)");
    assertContains(refresh, "changeBadgeView.setText(renderBadge(snapshot))");
    assertContains(refresh, "announceAdbChanges(snapshot)");
    assertContains(activity, "RouterService.observeChanges(");
  }

  private static void themeProvidesDarkStatusShell() throws IOException {
    String theme = read("app/src/dev/mbanucu/phonerouter/AppTheme.java");
    String styles = read("app/res/values/styles.xml");
    String manifest = read("app/AndroidManifest.xml");

    assertContains(theme, "GradientDrawable");
    assertContains(theme, "setCornerRadius(");
    assertContains(styles, "Theme.Material.NoActionBar");
    assertContains(manifest, "@style/AppTheme");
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
