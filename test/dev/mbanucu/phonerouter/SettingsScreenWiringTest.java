package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Wiring test: Settings is a single reliability/adb/ngrok/danger screen driven by shared state,
 * confirms dangerous actions, preserves task management, and syncs adb changes live.
 */
public final class SettingsScreenWiringTest {
  public static void main(String[] args) throws IOException {
    mainActivityHostsSettingsPanelRefreshedFromSharedState();
    listPageRendersClickableSectionTilesOnly();
    subpagesProvideBackAndResetScroll();
    reliabilityShowsBatteryBootRestartAndForegroundNotification();
    bootRestartPreferenceIsPersistedAndGatesBootReceiver();
    adbSurfaceExplainsGuardAndCopiesExactCommands();
    ngrokTokenAndQuotaSourceSelectionPreserved();
    domainAndLifecycleControlsPreserved();
    dangerZoneConfirmsRotateLeakAndKillWithBlastRadius();
    adbSyncRefreshesSettingsControlsAndCopiesWithoutSecrets();
    stringsDescribeSettingsBehavior();
    System.out.println("PASS SettingsScreenWiringTest");
  }

  private static void mainActivityHostsSettingsPanelRefreshedFromSharedState() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String settings = methodBody(activity, "private View buildSettingsScreen()");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");

    assertContains(activity, "new SettingsPanel(");
    assertContains(settings, "settingsPanel");
    assertContains(settings, "return settingsPanel;");
    assertNotContains(settings, "createScreen(");
    assertNotContains(settings, "settingsView");
    assertContains(activity, "private SettingsPanel.Actions settingsActions()");
    assertContains(refresh, "settingsPanel.refresh(snapshot);");
    assertContains(activity, "RouterService.observeChanges(");
  }

  private static void listPageRendersClickableSectionTilesOnly() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");
    String list = methodBody(panel, "private void renderList(SettingsView view)");

    assertContains(panel, "new SettingsNavigation()");
    assertContains(list, "view.listTiles()");
    assertContains(list, "setOnClickListener(");
    assertContains(list, "scroll.scrollTo(0, 0)");
    assertContains(list, "navigation.open(");
    assertContains(list, "page().label()");
    assertNotContains(list, "AppTheme.button(");
    assertNotContains(list, "AlertDialog");
    assertNotContains(list, "new Switch(");
    assertNotContains(list, "Spinner");
    assertNotContains(list, "EditText");
    assertNotContains(list, "actions.");
    assertNotContains(list, "batteryStatusView");
    assertNotContains(list, "ngrokTokenInput");
  }

  private static void subpagesProvideBackAndResetScroll() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");
    String back = methodBody(panel, "private void addBackLink()");
    String rebuild = methodBody(panel, "private void rebuildSubpage()");

    assertContains(back, "\"\u2039 Settings\"");
    assertContains(back, "navigation.back()");
    assertContains(back, "scroll.scrollTo(0, 0)");
    assertContains(back, "renderList(");
    assertContains(rebuild, "addBackLink()");
    assertContains(rebuild, "navigation.page()");
    assertContains(rebuild, "buildReliabilityPage()");
    assertContains(rebuild, "buildAdbPage()");
    assertContains(rebuild, "buildNgrokPage()");
    assertContains(rebuild, "buildDomainPage()");
    assertContains(rebuild, "buildLifecyclePage()");
    assertContains(rebuild, "buildDangerPage()");
    assertContains(panel, "void showPage(SettingsNavigation.Page page)");
    assertContains(panel, "navigation.open(page)");
  }

  private static void reliabilityShowsBatteryBootRestartAndForegroundNotification()
      throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");

    assertContains(panel, "\"Battery exemption\"");
    assertContains(panel, "batteryStatusView.setText(view.batterySummary())");
    assertContains(panel, "batteryPillView.setText(view.batteryPill())");
    assertContains(panel, "requestBatteryExemptionButton.setEnabled(view.batteryRequestVisible())");
    assertContains(panel, "requestBatteryExemptionButton.setVisibility(");
    assertContains(panel, "batteryStatusView.setTextColor(");
    assertContains(panel, "\"Restart on boot\"");
    assertContains(panel, "\"Start the directory after reboot / app update\"");
    assertContains(panel, "\"Foreground notification\"");
    assertContains(
        panel, "\"Persistent notification with route health; required for the service.\"");
    assertContains(panel, "new Switch(");
    assertContains(panel, "bootRestartSwitch");
    assertContains(panel, "foregroundNotificationSwitch");
    assertContains(panel, "actions.saveBootRestartEnabled(");
    assertContains(panel, "BatteryExemptionStatus");
    assertContains(panel, "SettingsViewModel");
    assertContains(activity, "PowerManager");
    assertContains(activity, "isIgnoringBatteryOptimizations(getPackageName())");
    assertContains(activity, "Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS");
    assertContains(activity, "Uri.parse(\"package:\" + getPackageName())");
    assertContains(activity, "Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS");
    assertContains(activity, "BootRestartPreference");
    assertContains(activity, "new BootRestartStore(");
  }

  private static void bootRestartPreferenceIsPersistedAndGatesBootReceiver() throws IOException {
    String store = read("app/src/dev/mbanucu/phonerouter/BootRestartStore.java");
    String receiver = read("app/src/dev/mbanucu/phonerouter/BootReceiver.java");
    String settings = read("app/src/dev/mbanucu/phonerouter/core/ServerSettings.java");

    assertContains(store, "BootRestart.Store");
    assertContains(store, "BootRestartPreference.Store");
    assertContains(store, "ServerSettings.BOOT_RESTART_ENABLED_KEY");
    assertContains(store, "commit()");
    assertContains(store, "getBoolean(");
    assertContains(settings, "BOOT_RESTART_ENABLED_KEY");
    assertContains(receiver, "new BootRestartPreference(");
    assertContains(receiver, "if (!preference.isEnabled())");
  }

  private static void adbSurfaceExplainsGuardAndCopiesExactCommands() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");
    String viewModel = read("app/src/dev/mbanucu/phonerouter/core/ui/SettingsViewModel.java");
    String strings = read("app/res/values/strings.xml");

    assertContains(panel, "settings_adb_section_title");
    assertContains(panel, "\"Shell-only control\"");
    assertContains(panel, "Shell uid guard");
    assertContains(panel, "Every UI action has an adb equivalent");
    assertContains(panel, "Typeface.MONOSPACE");
    assertContains(panel, "SettingsViewModel.adbCommands()");
    assertContains(panel, "action_copy_commands");
    assertContains(panel, "actions.copyCommands(");
    assertContains(
        viewModel, "adb shell content call --uri content://dev.mbanucu.phonerouter.control");
    assertContains(strings, "settings_adb_section_title");
    assertContains(strings, "action_copy_commands");
    assertContains(strings, "message_commands_copied");
  }

  private static void ngrokTokenAndQuotaSourceSelectionPreserved() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");

    assertContains(panel, "ngrokTokenInput");
    assertContains(panel, "saveNgrokTokenButton");
    assertContains(panel, "clearNgrokTokenButton");
    assertContains(panel, "ngrokTokenStatusView");
    assertContains(panel, "quotaSourceSpinner");
    assertContains(panel, "saveQuotaSourceButton");
    assertContains(panel, "QuotaSourceSelection");
    assertContains(panel, "R.string.settings_quota_source_hint");
    assertContains(panel, "R.string.settings_ngrok_import_hint");
    assertContains(panel, "actions.saveNgrokToken(");
    assertContains(panel, "actions.clearNgrokToken()");
    assertContains(panel, "actions.saveQuotaSource(");
    assertContains(activity, "ServerSettings.QUOTA_SOURCE_KEY");
    assertContains(activity, "QuotaSourceSelection.fromStoredValue");
    assertContains(activity, "ngrokTokenStore.save(raw)");
    assertContains(activity, "ngrokTokenStore.clear()");
    assertContains(activity, "new NgrokQuotaCacheStore(this).clear()");
    assertContains(activity, "RouterService.ngrokTokenUpdated(ChangeActor.UI)");
    assertContains(activity, ".importPending()");
    assertContains(activity, "NgrokTokenImporter.Outcome");
    assertContains(activity, "importNgrokTokenFile();");
  }

  private static void domainAndLifecycleControlsPreserved() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");

    assertContains(panel, "domainInput");
    assertContains(panel, "saveDomainButton");
    assertContains(panel, "startButton");
    assertContains(panel, "stopButton");
    assertContains(panel, "listeningView");
    assertContains(panel, "actions.configuredListenAddress()");
    assertContains(panel, "actions.saveDomain(");
    assertContains(panel, "actions.startDirectory()");
    assertContains(panel, "actions.stopDirectory()");
    assertContains(activity, "configuredListenAddress()");
    assertContains(activity, "ServerSettings.directoryDomainFromStoredValue");
    assertContains(activity, "ServerSettings.DOMAIN_KEY");
    assertContains(activity, "RouterService.start(this, ChangeActor.UI)");
    assertContains(activity, "RouterService.stop(this, ChangeActor.UI)");
  }

  private static void dangerZoneConfirmsRotateLeakAndKillWithBlastRadius() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String strings = read("app/res/values/strings.xml");
    String rotateBody = methodBody(panel, "private void confirmRotateDirectoryToken()");
    String leakBody = methodBody(panel, "private void confirmRotateAll()");
    String killBody = methodBody(panel, "private void confirmKillSwitch()");

    assertContains(panel, "settings_danger_title");
    assertContains(panel, "\"Directory token\"");
    assertContains(panel, "Rotating invalidates every resolve client until they re-enroll.");
    assertContains(panel, "Leak-rotate also");
    assertContains(panel, "revokes all gadget tokens.");
    assertContains(panel, "copyDirectoryTokenButton");
    assertContains(panel, "rotateDirectoryTokenButton");
    assertContains(panel, "rotateAllButton");
    assertContains(panel, "killSwitchButton");
    assertContains(panel, "reenableButton");
    assertContains(rotateBody, "AlertDialog.Builder");
    assertContains(rotateBody, "setPositiveButton(");
    assertContains(rotateBody, "actions.rotateDirectoryToken()");
    assertContains(leakBody, "AlertDialog.Builder");
    assertContains(leakBody, "setPositiveButton(");
    assertContains(leakBody, "actions.rotateAllOnLeak()");
    assertContains(killBody, "AlertDialog.Builder");
    assertContains(killBody, "setPositiveButton(");
    assertContains(killBody, "actions.killSwitch()");
    assertContains(panel, "actions.reenable()");
    assertContains(panel, "actions.copyDirectoryToken()");
    assertContains(activity, "RouterService.rotateDirectoryToken(ChangeActor.UI)");
    assertContains(activity, "RouterService.rotateAllOnLeak(ChangeActor.UI)");
    assertContains(activity, "RouterService.kill(this, ChangeActor.UI)");
    assertContains(activity, "RouterService.reenable(this, ChangeActor.UI)");
    assertContains(strings, "confirm_rotate_directory_token_title");
    assertContains(strings, "confirm_rotate_directory_token_message");
    assertContains(strings, "confirm_rotate_all_title");
    assertContains(strings, "confirm_rotate_all_message");
    assertContains(strings, "confirm_kill_title");
    assertContains(strings, "confirm_kill_message");
  }

  private static void adbSyncRefreshesSettingsControlsAndCopiesWithoutSecrets() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");
    String refresh = methodBody(panel, "void refresh(AppStateSnapshot snapshot)");
    String reliability = methodBody(panel, "private void updateReliability(SettingsView view)");
    String ngrok = methodBody(panel, "private void updateNgrok(SettingsView view)");
    String danger = methodBody(panel, "private void updateDanger(SettingsView view)");

    assertContains(refresh, "viewModel.view(snapshot)");
    assertContains(refresh, "navigation.page() == SettingsNavigation.Page.LIST");
    assertContains(refresh, "renderList(view)");
    assertContains(refresh, "updateSubpage(view)");
    assertContains(refresh, "actions.batteryStatus()");
    assertContains(refresh, "actions.ngrokTokenSaved()");
    assertContains(refresh, "viewModel.setConfiguredDomain(");
    assertContains(danger, "startButton.setEnabled(view.canStart())");
    assertContains(danger, "stopButton.setEnabled(view.canStop())");
    assertContains(danger, "rotateAllButton.setEnabled(view.canRotateAllTunnels())");
    assertContains(danger, "copyDirectoryTokenButton.setEnabled(view.canCopyDirectoryToken())");
    assertContains(danger, "rotateDirectoryTokenButton.setEnabled(view.canRotateDirectoryToken())");
    assertContains(danger, "killSwitchButton.setEnabled(view.canKillSwitch())");
    assertContains(danger, "reenableButton.setEnabled(view.canReenable())");
    assertContains(danger, "reenableButton.setVisibility(");
    assertContains(reliability, "batteryStatusView.setText(view.batterySummary())");
    assertContains(reliability, "requestBatteryExemptionButton.setVisibility(");
    assertContains(ngrok, "clearNgrokTokenButton.setEnabled(view.ngrokTokenSaved())");
    assertContains(activity, "private SettingsPanel settingsPanel;");
    assertContains(activity, "RouterService.observeChanges(");
    assertContains(panel, "new AlertDialog.Builder(getContext())");
    assertNotContains(panel, "getExternalFilesDir");
    assertNotContains(panel, "Files.write");
    assertNotContains(panel, "Log.");
    assertNotContains(panel, "System.out");
    assertNotContains(panel, "System.err");
    assertNoLoggedTokenLine(activity);
    assertNoLoggedTokenLine(panel);
  }

  private static void stringsDescribeSettingsBehavior() throws IOException {
    String strings = read("app/res/values/strings.xml");
    String viewModel = read("app/src/dev/mbanucu/phonerouter/core/ui/SettingsViewModel.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");

    assertContains(strings, "settings_reliability_title");
    assertContains(strings, "settings_adb_section_title");
    assertContains(strings, "settings_danger_title");
    assertContains(strings, "settings_lifecycle_title");
    assertContains(strings, "settings_ngrok_usage_title");
    assertContains(strings, "settings_domain_title");
    assertContains(strings, "action_copy_commands");
    assertContains(strings, "message_commands_copied");
    assertContains(strings, "confirm_rotate_directory_token_title");
    assertContains(strings, "confirm_rotate_directory_token_message");
    assertContains(viewModel, "adb shell content call");
    assertContains(panel, "\"Rotating invalidates every resolve client until they re-enroll.");
    assertContains(panel, "\"Start the directory after reboot / app update\"");
    assertContains(
        panel, "\"Persistent notification with route health; required for the service.\"");
    assertContains(panel, "\"Battery exemption\"");
  }

  private static void assertNoLoggedTokenLine(String source) {
    for (String line : source.split("\n")) {
      String lower = line.toLowerCase(Locale.ROOT);
      if (!(lower.contains("log.")
          || lower.contains("system.out")
          || lower.contains("system.err"))) {
        continue;
      }
      boolean logsSecret =
          lower.contains("token")
              || lower.contains("plaintext")
              || lower.contains("revealedgadgettoken")
              || lower.contains(".token()");
      if (logsSecret) {
        throw new AssertionError("plaintext token may not be logged: " + line.trim());
      }
    }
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
