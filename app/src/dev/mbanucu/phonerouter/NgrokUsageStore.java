package dev.mbanucu.phonerouter;

import android.content.Context;
import android.content.SharedPreferences;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaTracker;
import java.util.Objects;
import java.util.Optional;

/** Persists the directory-counted monthly ngrok usage in app settings preferences. */
final class NgrokUsageStore implements NgrokQuotaTracker.Store {
  private final SharedPreferences preferences;

  NgrokUsageStore(Context context) {
    this.preferences =
        Objects.requireNonNull(context, "context")
            .getSharedPreferences(ServerSettings.PREFERENCES_NAME, Context.MODE_PRIVATE);
  }

  @Override
  public Optional<NgrokQuotaTracker.StoredUsage> load() {
    String month = preferences.getString(ServerSettings.NGROK_USAGE_MONTH_KEY, "");
    long requests = preferences.getLong(ServerSettings.NGROK_USAGE_REQUESTS_KEY, 0L);
    long bytes = preferences.getLong(ServerSettings.NGROK_USAGE_BYTES_KEY, 0L);
    if (month == null || month.isBlank() || requests < 0 || bytes < 0) {
      return Optional.empty();
    }
    try {
      return Optional.of(new NgrokQuotaTracker.StoredUsage(month, requests, bytes));
    } catch (IllegalArgumentException error) {
      return Optional.empty();
    }
  }

  @Override
  public void persist(NgrokQuotaTracker.StoredUsage usage) {
    Objects.requireNonNull(usage, "usage");
    boolean persisted =
        preferences
            .edit()
            .putString(ServerSettings.NGROK_USAGE_MONTH_KEY, usage.month())
            .putLong(ServerSettings.NGROK_USAGE_REQUESTS_KEY, usage.requests())
            .putLong(ServerSettings.NGROK_USAGE_BYTES_KEY, usage.bytes())
            .commit();
    if (!persisted) {
      throw new IllegalStateException("failed to persist ngrok quota usage");
    }
  }
}
