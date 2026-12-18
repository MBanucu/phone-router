package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: boot restart flag, battery exemption UI and manifest permissions. */
public final class BatteryBootWiringTest {
  public static void main(String[] args) throws IOException {
    manifestDeclaresMinimalBootAndBatteryEntries();
    bootReceiverRestartsOnlyPersistedRunningService();
    routerServicePersistsRunningFlagOnStartAndExplicitStop();
    mainActivityShowsBatteryStatusAndRequestsExemption();
    System.out.println("PASS BatteryBootWiringTest");
  }

  private static void manifestDeclaresMinimalBootAndBatteryEntries() throws IOException {
    String manifest = Files.readString(Path.of("app/AndroidManifest.xml"));

    assertContains(manifest, "android:name=\"android.permission.RECEIVE_BOOT_COMPLETED\"");
    assertContains(
        manifest, "android:name=\"android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS\"");
    assertContains(manifest, "android:name=\".BootReceiver\"");
    assertContains(manifest, "android:exported=\"false\"");
    assertContains(manifest, "android.intent.action.BOOT_COMPLETED");
    assertNotContains(manifest, "android.permission.WAKE_LOCK");
    assertNotContains(manifest, "android.permission.SCHEDULE_EXACT_ALARM");
  }

  private static void bootReceiverRestartsOnlyPersistedRunningService() throws IOException {
    String receiver =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/BootReceiver.java"));
    String store =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/BootRestartStore.java"));

    assertContains(receiver, "extends BroadcastReceiver");
    assertContains(receiver, "Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())");
    assertContains(receiver, "new BootRestart(store)");
    assertContains(receiver, "new BootRestartPreference(store)");
    assertContains(receiver, "if (!restart.shouldRestartOnBoot())");
    assertContains(receiver, "context.startForegroundService(");
    assertContains(receiver, "ServiceState.ACTION_START");
    assertContains(store, "implements BootRestart.Store");
    assertContains(store, "ServerSettings.SERVICE_WAS_RUNNING_KEY");
    assertContains(store, "Context.MODE_PRIVATE");
  }

  private static void routerServicePersistsRunningFlagOnStartAndExplicitStop() throws IOException {
    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertContains(service, "private BootRestart bootRestart;");
    assertContains(service, "bootRestart = new BootRestart(new BootRestartStore(this));");
    assertContains(service, "restart.recordStarted();");
    assertContains(service, "restart.recordStopped();");
    String stopRouter =
        service.substring(service.indexOf("private void stopRouter(ChangeActor actor)"));
    assertContains(stopRouter, "persistServiceRunning(false);");
    String onStart = service.substring(service.indexOf("public int onStartCommand("));
    assertContains(onStart, "startHttpServer();");
    assertContains(onStart, "persistServiceRunning(true);");
  }

  private static void mainActivityShowsBatteryStatusAndRequestsExemption() throws IOException {
    String activity =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));
    String panel = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/SettingsPanel.java"));
    String strings = Files.readString(Path.of("app/res/values/strings.xml"));

    assertContains(activity, "BatteryExemptionStatus");
    assertContains(activity, "PowerManager");
    assertContains(activity, "isIgnoringBatteryOptimizations(getPackageName())");
    assertContains(panel, "batteryStatusView.setText(view.batterySummary())");
    assertContains(panel, "requestBatteryExemptionButton.setEnabled(view.batteryRequestVisible())");
    assertContains(activity, "Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS");
    assertContains(activity, "Uri.parse(\"package:\" + getPackageName())");
    assertContains(activity, "Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS");
    assertContains(strings, "action_request_battery_exemption");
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
