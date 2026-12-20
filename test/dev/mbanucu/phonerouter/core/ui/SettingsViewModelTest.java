package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.BatteryExemptionStatus;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSourceSelection;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the Android-free Settings screen model. */
public final class SettingsViewModelTest {
  public static void main(String[] args) {
    defaultsShowOptimizedBatteryAutoSourceAndNoToken();
    batteryStatusDrivesSummaryPillAndRequestVisibility();
    directoryActionsFollowRunningAndKillSwitchState();
    dangerActionsRequireRunningAndAvailableTokens();
    configValuesFlowIntoView();
    listTilesExposeEachSectionWithLiveSummary();
    adbCommandsExposeShellSurfaceExamples();
    rejectsInvalidInput();
    System.out.println("PASS SettingsViewModelTest");
  }

  private static void defaultsShowOptimizedBatteryAutoSourceAndNoToken() {
    SettingsViewModel viewModel = new SettingsViewModel();

    SettingsView view = viewModel.view(snapshot(false, false, false, Optional.empty()));

    assertEquals(BatteryExemptionStatus.OPTIMIZED, view.batteryStatus());
    assertEquals(QuotaSourceSelection.AUTO, view.quotaSource());
    assertEquals(false, view.ngrokTokenSaved());
    assertEquals(true, view.bootRestartEnabled());
    assertEquals(true, view.foregroundNotificationRequired());
  }

  private static void batteryStatusDrivesSummaryPillAndRequestVisibility() {
    SettingsViewModel viewModel = new SettingsViewModel();

    viewModel.setBatteryStatus(BatteryExemptionStatus.EXEMPT);
    SettingsView exempt = viewModel.view(snapshot(true, false, false, Optional.empty()));
    assertEquals(
        "Granted \u2014 Android won't kill the directory in Doze.", exempt.batterySummary());
    assertEquals("granted", exempt.batteryPill());
    assertEquals(false, exempt.batteryRequestVisible());

    viewModel.setBatteryStatus(BatteryExemptionStatus.OPTIMIZED);
    SettingsView optimized = viewModel.view(snapshot(true, false, false, Optional.empty()));
    assertEquals(
        "Not granted \u2014 Android may kill the directory in Doze.", optimized.batterySummary());
    assertEquals("needs grant", optimized.batteryPill());
    assertEquals(true, optimized.batteryRequestVisible());
  }

  private static void directoryActionsFollowRunningAndKillSwitchState() {
    SettingsViewModel viewModel = new SettingsViewModel();

    SettingsView running = viewModel.view(snapshot(true, false, false, Optional.empty()));
    assertEquals(true, running.directoryRunning());
    assertEquals(false, running.killSwitchEngaged());
    assertEquals(false, running.canStart());
    assertEquals(true, running.canStop());
    assertEquals(true, running.canRotateAllTunnels());
    assertEquals(true, running.canKillSwitch());
    assertEquals(false, running.canReenable());

    SettingsView stopped = viewModel.view(snapshot(false, false, false, Optional.empty()));
    assertEquals(true, stopped.canStart());
    assertEquals(false, stopped.canStop());
    assertEquals(false, stopped.canRotateAllTunnels());

    SettingsView killed = viewModel.view(snapshot(false, true, false, Optional.empty()));
    assertEquals(false, killed.canStart());
    assertEquals(false, killed.canKillSwitch());
    assertEquals(true, killed.canReenable());
  }

  private static void dangerActionsRequireRunningAndAvailableTokens() {
    SettingsViewModel viewModel = new SettingsViewModel();

    SettingsView stopped = viewModel.view(snapshot(false, false, false, Optional.empty()));
    assertEquals(false, stopped.canCopyDirectoryToken());
    assertEquals(false, stopped.canRotateDirectoryToken());
    assertEquals("Start the service to manage the token", stopped.directoryTokenState());

    SettingsView tokensHidden =
        viewModel.view(snapshot(true, false, false, Optional.of("pr_dir_secret")));
    assertEquals(false, tokensHidden.tokensAvailable());
    assertEquals(false, tokensHidden.canCopyDirectoryToken());
    assertEquals(false, tokensHidden.canRotateDirectoryToken());

    SettingsView noTokenInMemory = viewModel.view(snapshot(true, false, true, Optional.empty()));
    assertEquals(false, noTokenInMemory.canCopyDirectoryToken());
    assertEquals(true, noTokenInMemory.canRotateDirectoryToken());
    assertEquals(
        "No token in memory \u2014 rotate to reveal a new token",
        noTokenInMemory.directoryTokenState());

    SettingsView tokenAvailable =
        viewModel.view(snapshot(true, false, true, Optional.of("pr_dir_secret")));
    assertEquals(true, tokenAvailable.canCopyDirectoryToken());
    assertEquals(true, tokenAvailable.canRotateDirectoryToken());
    assertEquals("Current token available to copy", tokenAvailable.directoryTokenState());
  }

  private static void configValuesFlowIntoView() {
    SettingsViewModel viewModel = new SettingsViewModel();
    viewModel.setBootRestartEnabled(false);
    viewModel.setNgrokTokenSaved(true);
    viewModel.setQuotaSource(QuotaSourceSelection.OAUTH);

    SettingsView view = viewModel.view(snapshot(true, false, true, Optional.empty()));

    assertEquals(false, view.bootRestartEnabled());
    assertEquals(true, view.ngrokTokenSaved());
    assertEquals(QuotaSourceSelection.OAUTH, view.quotaSource());
  }

  private static void listTilesExposeEachSectionWithLiveSummary() {
    SettingsViewModel viewModel = new SettingsViewModel();
    viewModel.setConfiguredDomain("router.example.test");
    viewModel.setQuotaSource(QuotaSourceSelection.SCOPED_PAT);
    viewModel.setNgrokTokenSaved(true);
    viewModel.setBootRestartEnabled(false);
    SettingsView view = viewModel.view(snapshot(true, false, true, Optional.empty()));

    List<SettingsListTile> tiles = view.listTiles();

    assertEquals(6, tiles.size());
    assertEquals(SettingsNavigation.Page.RELIABILITY, tiles.get(0).page());
    assertContains(tiles.get(0).summary(), "Restart on boot off");
    assertEquals(SettingsNavigation.Page.ADB_SURFACE, tiles.get(1).page());
    assertEquals(SettingsNavigation.Page.NGROK, tiles.get(2).page());
    assertContains(tiles.get(2).summary(), "Scoped PAT");
    assertContains(tiles.get(2).summary(), "token saved");
    assertEquals(SettingsNavigation.Page.DOMAIN, tiles.get(3).page());
    assertEquals("router.example.test", tiles.get(3).summary());
    assertEquals(SettingsNavigation.Page.LIFECYCLE, tiles.get(4).page());
    assertContains(tiles.get(4).summary(), "Running");
    assertEquals(SettingsNavigation.Page.DANGER, tiles.get(5).page());
    assertContains(tiles.get(5).summary(), "Directory token");
    assertEquals("Danger zone", tiles.get(5).page().label());

    SettingsView stopped = viewModel.view(snapshot(false, true, false, Optional.empty()));
    assertContains(stopped.listTiles().get(4).summary(), "Kill switch engaged");
  }

  private static void adbCommandsExposeShellSurfaceExamples() {
    SettingsViewModel viewModel = new SettingsViewModel();
    SettingsView view = viewModel.view(snapshot(true, false, false, Optional.empty()));
    String commands = view.adbCommands();
    String base =
        "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method ";

    assertContains(commands, base + "status");
    assertContains(commands, base + "create-route --arg '{");
    assertContains(commands, base + "update-route --arg '{");
    assertContains(commands, base + "delete-route --arg herdr");
    assertContains(commands, base + "set-domain --arg t-shirt-selected-stingily.ngrok-free.dev");
    assertContains(commands, base + "create-gadget --arg laptop-agent --extra provider:s:nixos");
    assertContains(commands, base + "rotate --extra route:s:herdr");
    assertContains(commands, base + "rotate-directory-token");
    assertContains(commands, base + "start");
    assertContains(commands, base + "stop");
    assertContains(commands, base + "leak-rotate");
    assertContains(commands, base + "kill-switch-on");
    assertContains(commands, base + "kill-switch-off");
    assertContains(commands, "# status");
  }

  private static void rejectsInvalidInput() {
    SettingsViewModel viewModel = new SettingsViewModel();
    assertThrows(NullPointerException.class, () -> viewModel.view(null));
    assertThrows(NullPointerException.class, () -> viewModel.setBatteryStatus(null));
    assertThrows(NullPointerException.class, () -> viewModel.setQuotaSource(null));
    assertThrows(NullPointerException.class, () -> viewModel.setConfiguredDomain(null));
  }

  private static AppStateSnapshot snapshot(
      boolean running,
      boolean killSwitchEngaged,
      boolean tokensAvailable,
      Optional<String> directoryToken) {
    return new AppStateSnapshot(
        running,
        killSwitchEngaged,
        tokensAvailable,
        ServiceListSnapshot.empty(),
        ProviderQuotaSnapshot.empty(),
        NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN),
        new TokenManagementView("", directoryToken, Optional.empty()),
        List.of(),
        List.of(),
        List.of(),
        Map.of(),
        0,
        NetworkGraph.empty());
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
