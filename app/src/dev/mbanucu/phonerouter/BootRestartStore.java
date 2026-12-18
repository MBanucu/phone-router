package dev.mbanucu.phonerouter;

import android.content.Context;
import android.content.SharedPreferences;
import dev.mbanucu.phonerouter.core.BootRestart;
import dev.mbanucu.phonerouter.core.ServerSettings;
import java.util.Objects;

/** Persists the Android-free boot restart flag in the app settings preferences. */
final class BootRestartStore implements BootRestart.Store {
  private final SharedPreferences preferences;

  BootRestartStore(Context context) {
    this.preferences =
        Objects.requireNonNull(context, "context")
            .getSharedPreferences(ServerSettings.PREFERENCES_NAME, Context.MODE_PRIVATE);
  }

  @Override
  public boolean wasRunning() {
    return preferences.getBoolean(ServerSettings.SERVICE_WAS_RUNNING_KEY, false);
  }

  @Override
  public void persistRunning(boolean running) {
    boolean persisted =
        preferences.edit().putBoolean(ServerSettings.SERVICE_WAS_RUNNING_KEY, running).commit();
    if (!persisted) {
      throw new IllegalStateException("failed to persist service running flag");
    }
  }
}
