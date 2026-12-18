package dev.mbanucu.phonerouter;

import android.content.Context;
import android.content.SharedPreferences;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.ngrok.NgrokToken;
import dev.mbanucu.phonerouter.core.ngrok.NgrokTokenImporter;
import dev.mbanucu.phonerouter.core.ngrok.PatQuotaSource;
import java.io.File;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;

/** Stores the ngrok MCP token app-privately and imports a pushed external token file. */
final class NgrokTokenStore implements PatQuotaSource.TokenSource, NgrokTokenImporter.TokenSink {
  private final SharedPreferences preferences;
  private final File externalFilesDirectory;

  NgrokTokenStore(Context context) {
    Context application = Objects.requireNonNull(context, "context").getApplicationContext();
    preferences =
        application.getSharedPreferences(ServerSettings.PREFERENCES_NAME, Context.MODE_PRIVATE);
    externalFilesDirectory = application.getExternalFilesDir(null);
  }

  @Override
  public Optional<String> read() {
    String stored = preferences.getString(ServerSettings.NGROK_TOKEN_KEY, "");
    if (stored == null || stored.isEmpty()) {
      return Optional.empty();
    }
    try {
      return Optional.of(NgrokToken.normalize(stored));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  @Override
  public void save(String rawToken) {
    String token = NgrokToken.normalize(rawToken);
    if (!preferences.edit().putString(ServerSettings.NGROK_TOKEN_KEY, token).commit()) {
      throw new IllegalStateException("failed to persist ngrok token");
    }
  }

  void clear() {
    if (!preferences.edit().remove(ServerSettings.NGROK_TOKEN_KEY).commit()) {
      throw new IllegalStateException("failed to clear ngrok token");
    }
  }

  boolean hasToken() {
    return read().isPresent();
  }

  NgrokTokenImporter.Outcome importPending() throws IOException {
    if (externalFilesDirectory == null) {
      return NgrokTokenImporter.Outcome.NONE;
    }
    return NgrokTokenImporter.importIfPresent(externalFilesDirectory.toPath(), this);
  }
}
