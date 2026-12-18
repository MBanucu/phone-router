package dev.mbanucu.phonerouter;

import android.content.Context;
import android.content.SharedPreferences;
import dev.mbanucu.phonerouter.core.KillSwitch;
import dev.mbanucu.phonerouter.core.ServerSettings;
import java.util.Objects;

/** Persists the Android-free kill switch flag in the app settings preferences. */
final class KillSwitchStore implements KillSwitch.Store {
  private final SharedPreferences preferences;

  KillSwitchStore(Context context) {
    this.preferences =
        Objects.requireNonNull(context, "context")
            .getSharedPreferences(ServerSettings.PREFERENCES_NAME, Context.MODE_PRIVATE);
  }

  @Override
  public boolean isEngaged() {
    return preferences.getBoolean(ServerSettings.KILL_SWITCH_KEY, false);
  }

  @Override
  public void persistEngaged(boolean engaged) {
    boolean persisted =
        preferences.edit().putBoolean(ServerSettings.KILL_SWITCH_KEY, engaged).commit();
    if (!persisted) {
      throw new IllegalStateException("failed to persist kill switch flag");
    }
  }
}
