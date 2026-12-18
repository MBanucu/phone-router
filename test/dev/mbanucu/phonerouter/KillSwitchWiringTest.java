package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: leak rotate-all and kill switch controls are wired through service, boot and UI. */
public final class KillSwitchWiringTest {
  public static void main(String[] args) throws IOException {
    routerServiceWiresLeakRotationKillAndReenable();
    bootReceiverRespectsPersistedKillFlag();
    killSwitchStoreUsesSettingsKeyFailClosed();
    mainActivityOffersConfirmRotateAndKillAndReenable();
    stringsProvideEmergencyControlLabels();
    System.out.println("PASS KillSwitchWiringTest");
  }

  private static void routerServiceWiresLeakRotationKillAndReenable() throws IOException {
    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertContains(service, "new KillSwitchStore(this)");
    assertContains(service, "KillSwitch killSwitch = killSwitch();");
    assertContains(service, "killSwitch.engage();");
    assertContains(service, "killSwitch.reenable();");
    assertContains(service, "stopDirectoryListeners();");
    assertContains(service, "handler.killSwitch(store, this::stopDirectoryListeners)");
    assertContains(service, "ControlRecorder.NONE");
    assertContains(
        service, "public static Optional<LeakRotation.Result> rotateAllOnLeak(ChangeActor actor)");
    assertContains(service, "publishedHandler");
    assertContains(service, ".rotateAllOnLeak(System.currentTimeMillis())");
    assertContains(service, "ServiceState.ACTION_KILL");
    assertContains(service, "ServiceState.ACTION_REENABLE");
    assertContains(service, "killSwitchStore().isEngaged()");
    assertContains(service, "persistServiceRunning(false);");
  }

  private static void bootReceiverRespectsPersistedKillFlag() throws IOException {
    String receiver =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/BootReceiver.java"));

    assertContains(receiver, "new KillSwitchStore(context)");
    assertContains(receiver, "KillSwitch.shouldRestartOnBoot(");
    assertContains(receiver, "if (!KillSwitch.shouldRestartOnBoot(");
  }

  private static void killSwitchStoreUsesSettingsKeyFailClosed() throws IOException {
    String store =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/KillSwitchStore.java"));
    String settings =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/core/ServerSettings.java"));

    assertContains(store, "implements KillSwitch.Store");
    assertContains(store, "ServerSettings.KILL_SWITCH_KEY");
    assertContains(store, "commit()");
    assertContains(settings, "KILL_SWITCH_KEY");
  }

  private static void mainActivityOffersConfirmRotateAndKillAndReenable() throws IOException {
    String activity =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));
    String panel = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/SettingsPanel.java"));

    assertContains(panel, "rotateAllButton");
    assertContains(panel, "killSwitchButton");
    assertContains(panel, "reenableButton");
    assertContains(panel, "confirmRotateAll()");
    assertContains(panel, "confirmKillSwitch()");
    assertContains(activity, "killSwitchButton");
    assertContains(activity, "reenableButton");
    assertContains(activity, "confirmKillSwitch()");
    assertContains(activity, "RouterService.rotateAllOnLeak(ChangeActor.UI)");
    assertContains(activity, "RouterService.kill(this, ChangeActor.UI)");
    assertContains(activity, "RouterService.reenable(this, ChangeActor.UI)");
    assertContains(activity, "new AlertDialog.Builder(this)");
    assertContains(activity, "killSwitchStore.isEngaged()");
  }

  private static void stringsProvideEmergencyControlLabels() throws IOException {
    String strings = Files.readString(Path.of("app/res/values/strings.xml"));

    assertContains(strings, "action_rotate_all");
    assertContains(strings, "confirm_rotate_all_title");
    assertContains(strings, "confirm_rotate_all_message");
    assertContains(strings, "action_kill_switch");
    assertContains(strings, "confirm_kill_title");
    assertContains(strings, "confirm_kill_message");
    assertContains(strings, "action_reenable");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }
}
