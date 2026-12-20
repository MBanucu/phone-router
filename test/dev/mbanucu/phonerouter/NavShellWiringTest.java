package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Wiring test: the bottom navigation shell exposes seven destinations with badges, the Status
 * screen renders health/domain/quota/confirmed kill switch/recent events/synced indicator, and the
 * other destinations host the existing sections without losing actions.
 */
public final class NavShellWiringTest {
  public static void main(String[] args) throws IOException {
    shellBuildsSevenBottomNavigationDestinations();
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

  private static void shellBuildsSevenBottomNavigationDestinations() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String navigation = read("app/src/dev/mbanucu/phonerouter/BottomNavigationBar.java");

    assertContains(activity, "new BottomNavigationBar(");
    assertContains(activity, "AppScreen.values()");
    assertContains(activity, "EnumMap<AppScreen, View>");
    assertContains(activity, "selectScreen(AppScreen screen)");
    assertContains(navigation, "AppScreen.values()");
    assertContains(navigation, "NavigationViewModel.tabLabel(");
    navigationIconsAreCenteredAboveLabels(navigation);
    for (String label :
        new String[] {"Status", "Graph", "Routes", "Gadgets", "Providers", "Audit", "Settings"}) {
      assertContains(activity, "AppScreen." + label.toUpperCase());
    }
  }

  private static void navigationIconsAreCenteredAboveLabels(String navigation) {
    assertContains(navigation, "tab.setOrientation(VERTICAL)");
    assertContains(navigation, "icon.setGravity(Gravity.CENTER)");
    assertContains(navigation, "label.setGravity(Gravity.CENTER)");
    assertTrue(
        navigation.indexOf("tab.addView(icon)") < navigation.indexOf("tab.addView(label)"),
        "navigation icon must sit above its label");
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
    assertContains(activity, "statusQuotaSourceView.setText(ngrokQuotaViewModel.sourceLine())");
    assertContains(activity, "statusQuotaView.setText(ngrokQuotaViewModel.summaryText())");
    assertContains(activity, "quotaMetricsContainer");
    assertContains(activity, "createMetricRow(");
    assertContains(activity, "ngrokQuotaViewModel.metrics(now)");
    assertContains(activity, "createUsageMeter()");
    assertNotContains(activity, "ngrokQuotaViewModel.view(");
    assertNotContains(activity, "requestMeterLabel");
    assertNotContains(activity, "byteMeterLabel");
    assertNotContains(activity, "tcpMeterLabel");
    assertNotContains(activity, "quotaViewModel.summary()");
    String status = methodBody(activity, "private View buildStatusScreen()");
    String settings = methodBody(activity, "private View buildSettingsScreen()");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");
    assertNotContains(status, "quotaView");
    assertContains(activity, "attentionSectionLabel");
    assertContains(activity, "attentionTiles");
    assertContains(activity, "renderAttentionTiles(");
    assertNotContains(activity, "attentionCard");
    assertContains(activity, "recentEventsView.setText(renderRecentEvents(snapshot))");
    assertContains(activity, "statusViewModel.view(snapshot, now)");
    assertContains(activity, "confirmKillSwitch()");
    assertContains(activity, "new AlertDialog.Builder(this)");
    assertContains(activity, "RouterService.kill(this, ChangeActor.UI)");
    assertContains(activity, "RouterService.reenable(this, ChangeActor.UI)");
    statusPolishPutsAttentionFirstAndMakesItTappable(activity, status, settings, refresh);
    quotaMetersShowPercentLabelsAndHumanDetails(activity, status, refresh);
    domainIsTappableToCopyAndLongPressToOpen(activity, refresh);
    killSwitchIsDemotedBelowRecentEvents(status);
    syncedBadgeNamesLastChangeActorAndTime(activity, refresh);
    routesHealthUsesToneCtaAndRouteNavigation(activity, status, refresh);
  }

  private static void statusPolishPutsAttentionFirstAndMakesItTappable(
      String activity, String status, String settings, String refresh) throws IOException {
    assertTrue(
        status.indexOf("attentionSectionLabel =") < status.indexOf("LinearLayout directoryCard"),
        "Needs attention section must be the first Status section");
    assertNotContains(status, "attentionCard");
    assertContains(status, "attentionSectionLabel");
    assertContains(status, "content.addView(attentionSectionLabel);");
    assertContains(status, "attentionTiles");
    String tiles = methodBody(activity, "private void renderAttentionTiles(StatusView status)");
    assertContains(tiles, "for (StatusAttentionItem item : status.attentionItems())");
    assertContains(tiles, "createAttentionTile(item)");
    String tile =
        methodBody(activity, "private View createAttentionTile(StatusAttentionItem item)");
    assertContains(tile, "AppTheme.card(this)");
    assertContains(tile, "item.title()");
    assertContains(tile, "item.detail()");
    assertContains(tile, "tile.setClickable(true)");
    assertContains(tile, "openAttentionTarget(item)");
    String open =
        methodBody(activity, "private void openAttentionTarget(StatusAttentionItem item)");
    assertContains(open, "item.routeName()");
    assertContains(open, "item.providerName()");
    assertContains(open, "item.target()");
    assertContains(open, "openRouteDetail(");
    assertContains(open, "openProviderDetail(");
    assertContains(open, "openSettingsPage(");
    assertContains(open, "SettingsNavigation.Page.DOMAIN");
    assertContains(open, "SettingsNavigation.Page.NGROK");
    assertContains(open, "routesPanel.showCreate()");
    String openSettings =
        methodBody(activity, "private void openSettingsPage(SettingsNavigation.Page page)");
    assertContains(openSettings, "selectScreen(AppScreen.SETTINGS)");
    assertContains(openSettings, "settingsPanel.showPage(page)");
    String settingsPanel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");
    assertContains(settingsPanel, "void showPage(SettingsNavigation.Page page)");
    String providerDetail =
        methodBody(activity, "private void openProviderDetail(String provider)");
    assertContains(providerDetail, "selectScreen(AppScreen.PROVIDERS)");
    assertContains(providerDetail, "providersPanel.showDetail(provider)");
    String providersPanel = read("app/src/dev/mbanucu/phonerouter/ProvidersPanel.java");
    assertContains(providersPanel, "void showDetail(String provider)");
    assertContains(activity, "openRouteDetail(");
    assertContains(activity, "routesPanel.showDetail(");
    assertContains(refresh, "renderAttentionTiles(status)");
    assertContains(settingsPanel, "listeningView");
    assertContains(settingsPanel, "actions.configuredListenAddress()");
    assertContains(settingsPanel, "\"Listening: \"");
    assertNotContains(status, "listenLine");
    assertNotContains(status, "Listening:");
  }

  private static void quotaMetersShowPercentLabelsAndHumanDetails(
      String activity, String status, String refresh) {
    assertContains(status, "statusQuotaSourceView");
    assertContains(status, "quotaMetricsContainer");
    assertContains(activity, "createMetricRow(");
    assertContains(refresh, "ngrokQuotaViewModel.sourceLine()");
    assertContains(refresh, "ngrokQuotaViewModel.summaryText()");
    assertContains(refresh, "renderQuotaMetrics(now)");
    String row = methodBody(activity, "private View createMetricRow(NgrokQuotaMetric metric)");
    assertContains(row, "LinearLayout.VERTICAL");
    assertNotContains(row, "LinearLayout.HORIZONTAL");
    assertContains(row, "metric.text()");
    assertContains(row, "createUsageMeter()");
    assertContains(row, "metric.permille()");
    String meter = methodBody(activity, "private ProgressBar createUsageMeter()");
    assertContains(meter, "MATCH_PARENT");
    assertNotContains(meter, "72");
    String render = methodBody(activity, "private void renderQuotaMetrics(long now)");
    assertContains(render, "ngrokQuotaViewModel.metrics(now)");
    assertContains(render, "createMetricRow(metric)");
    assertContains(activity, "statusQuotaView.setText(ngrokQuotaViewModel.summaryText())");
  }

  private static void domainIsTappableToCopyAndLongPressToOpen(String activity, String refresh) {
    assertContains(activity, "domainView");
    assertContains(activity, "domainHintView");
    assertContains(activity, "copyDomain()");
    assertContains(activity, "domainView.setOnClickListener(");
    assertContains(activity, "domainView.setOnLongClickListener(");
    assertContains(activity, "Intent.ACTION_VIEW");
    assertContains(refresh, "domainView.setText(status.domainLine())");
    assertContains(refresh, "domainHintView.setText(");
    assertContains(refresh, "status.domainConfigured()");
    assertContains(refresh, "R.string.status_domain_not_configured_hint");
    String copy = methodBody(activity, "private void copyDomain()");
    assertContains(copy, "openSettingsPage(SettingsNavigation.Page.DOMAIN)");
    assertContains(activity, "message_domain_copied");
  }

  private static void killSwitchIsDemotedBelowRecentEvents(String status) {
    assertTrue(
        status.indexOf("LinearLayout eventsCard") < status.indexOf("statusKillFooter"),
        "Kill switch must be demoted below recent events");
    assertNotContains(status, "LinearLayout killCard");
    assertNotContains(status, "status_kill_switch_message");
    assertNotContains(status, "AppTheme.dangerButton(");
  }

  private static void syncedBadgeNamesLastChangeActorAndTime(String activity, String refresh) {
    assertContains(activity, "syncedView.setText(");
    assertContains(refresh, "statusViewModel.syncedLabel(snapshot, now, ZoneId.systemDefault())");
    assertContains(activity, "NavigationViewModel.changeSummary(snapshot)");
  }

  private static void routesHealthUsesToneCtaAndRouteNavigation(
      String activity, String status, String refresh) {
    assertContains(status, "routesStatusView");
    assertContains(status, "routesStatusView.setOnClickListener(");
    assertContains(refresh, "routesStatusView.setText(");
    assertContains(refresh, "status.routesLine()");
    assertContains(refresh, "status.routesCta()");
    assertContains(refresh, "routeHealthColor(status.routesTone())");
    assertContains(activity, "openRoutesTarget(");
    assertContains(activity, "routesPanel.showCreate()");
    assertContains(activity, "routesPanel.showDetail(");
  }

  private static void otherDestinationsHostExistingSectionsMovedAsIs() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String routes = methodBody(activity, "private View buildRoutesScreen()");
    String gadgets = methodBody(activity, "private View buildGadgetsScreen()");
    String providers = methodBody(activity, "private View buildProvidersScreen()");
    String audit = methodBody(activity, "private View buildAuditScreen()");
    String settings = methodBody(activity, "private View buildSettingsScreen()");
    String settingsPanel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");

    assertContains(routes, "routesPanel");
    assertNotContains(routes, "servicesView");
    assertContains(gadgets, "gadgetsPanel");
    assertNotContains(gadgets, "tokensView");
    assertNotContains(gadgets, "gadgetNameInput");
    assertNotContains(gadgets, "providerSpinner");
    assertNotContains(gadgets, "createTokenButton");
    assertNotContains(gadgets, "revokeTokenButton");
    assertContains(providers, "providersPanel");
    assertContains(audit, "auditLogPanel");
    assertContains(settings, "settingsPanel");
    assertContains(settings, "return settingsPanel;");
    assertContains(settingsPanel, "batteryStatusView");
    assertContains(settingsPanel, "requestBatteryExemptionButton");
    assertContains(settingsPanel, "startButton");
    assertContains(settingsPanel, "stopButton");
    assertContains(settingsPanel, "rotateAllButton");
    assertContains(settingsPanel, "copyDirectoryTokenButton");
    assertContains(settingsPanel, "rotateDirectoryTokenButton");
    assertContains(settingsPanel, "domainInput");
    assertContains(settingsPanel, "saveDomainButton");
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

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
