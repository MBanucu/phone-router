package dev.mbanucu.phonerouter;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import dev.mbanucu.phonerouter.core.BootRestart;
import dev.mbanucu.phonerouter.core.BootRestartPreference;
import dev.mbanucu.phonerouter.core.KillSwitch;
import dev.mbanucu.phonerouter.core.ServiceState;

/** Restarts RouterService after boot only when the user last left it running. */
public final class BootReceiver extends BroadcastReceiver {
  private static final String TAG = "BootReceiver";

  @Override
  public void onReceive(Context context, Intent intent) {
    if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
      return;
    }
    try {
      BootRestartStore store = new BootRestartStore(context);
      BootRestart restart = new BootRestart(store);
      if (!restart.shouldRestartOnBoot()) {
        return;
      }
      BootRestartPreference preference = new BootRestartPreference(store);
      if (!preference.isEnabled()) {
        return;
      }
      KillSwitch.Store killSwitchStore = new KillSwitchStore(context);
      if (!KillSwitch.shouldRestartOnBoot(killSwitchStore, restart)) {
        return;
      }
      context.startForegroundService(
          new Intent(context, RouterService.class).setAction(ServiceState.ACTION_START));
    } catch (RuntimeException error) {
      Log.w(TAG, "boot restart failed", error);
    }
  }
}
