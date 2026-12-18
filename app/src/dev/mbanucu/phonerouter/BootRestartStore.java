package dev.mbanucu.phonerouter;

import android.content.Context;
import android.content.SharedPreferences;
import dev.mbanucu.phonerouter.core.BootRestart;
import dev.mbanucu.phonerouter.core.BootRestartPreference;
import dev.mbanucu.phonerouter.core.ServerSettings;
import java.util.Objects;

/** Persists the Android-free boot restart flags in the app settings preferences. */
final class BootRestartStore implements BootRestart.Store, BootRestartPreference.Store {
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

  @Override
  public boolean isEnabled() {
    return preferences.getBoolean(ServerSettings.BOOT_RESTART_ENABLED_KEY, true);
  }

  @Override
  public void persistEnabled(boolean enabled) {
    boolean persisted =
        preferences.edit().putBoolean(ServerSettings.BOOT_RESTART_ENABLED_KEY, enabled).commit();
    if (!persisted) {
      throw new IllegalStateException("failed to persist boot restart preference");
    }
  }
}
