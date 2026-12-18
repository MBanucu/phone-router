package dev.mbanucu.phonerouter;

import android.content.Context;
import android.content.SharedPreferences;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.ngrok.OAuthTokenStore;
import dev.mbanucu.phonerouter.core.ngrok.OAuthTokens;
import java.util.Objects;
import java.util.Optional;

/** Stores ngrok MCP OAuth access/refresh tokens app-privately in SharedPreferences. */
final class NgrokOAuthTokenStore implements OAuthTokenStore {
  private final SharedPreferences preferences;

  NgrokOAuthTokenStore(Context context) {
    preferences =
        Objects.requireNonNull(context, "context")
            .getApplicationContext()
            .getSharedPreferences(ServerSettings.PREFERENCES_NAME, Context.MODE_PRIVATE);
  }

  @Override
  public Optional<OAuthTokens> read() {
    String access = preferences.getString(ServerSettings.NGROK_OAUTH_ACCESS_TOKEN_KEY, "");
    long expiresAt = preferences.getLong(ServerSettings.NGROK_OAUTH_EXPIRES_AT_KEY, -1L);
    if (access == null || access.isEmpty() || expiresAt <= 0) {
      return Optional.empty();
    }
    String refresh = preferences.getString(ServerSettings.NGROK_OAUTH_REFRESH_TOKEN_KEY, "");
    String scope = preferences.getString(ServerSettings.NGROK_OAUTH_SCOPE_KEY, "");
    try {
      return Optional.of(
          new OAuthTokens(
              access,
              refresh == null || refresh.isEmpty() ? Optional.empty() : Optional.of(refresh),
              expiresAt,
              scope == null || scope.isEmpty() ? Optional.empty() : Optional.of(scope)));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  @Override
  public void save(OAuthTokens tokens) {
    Objects.requireNonNull(tokens, "tokens");
    SharedPreferences.Editor editor =
        preferences
            .edit()
            .putString(ServerSettings.NGROK_OAUTH_ACCESS_TOKEN_KEY, tokens.accessToken())
            .putLong(ServerSettings.NGROK_OAUTH_EXPIRES_AT_KEY, tokens.expiresAtMillis());
    if (tokens.refreshToken().isPresent()) {
      editor.putString(ServerSettings.NGROK_OAUTH_REFRESH_TOKEN_KEY, tokens.refreshToken().get());
    } else {
      editor.remove(ServerSettings.NGROK_OAUTH_REFRESH_TOKEN_KEY);
    }
    if (tokens.scope().isPresent()) {
      editor.putString(ServerSettings.NGROK_OAUTH_SCOPE_KEY, tokens.scope().get());
    } else {
      editor.remove(ServerSettings.NGROK_OAUTH_SCOPE_KEY);
    }
    if (!editor.commit()) {
      throw new IllegalStateException("failed to persist ngrok OAuth tokens");
    }
  }

  @Override
  public void clear() {
    boolean cleared =
        preferences
            .edit()
            .remove(ServerSettings.NGROK_OAUTH_ACCESS_TOKEN_KEY)
            .remove(ServerSettings.NGROK_OAUTH_REFRESH_TOKEN_KEY)
            .remove(ServerSettings.NGROK_OAUTH_EXPIRES_AT_KEY)
            .remove(ServerSettings.NGROK_OAUTH_SCOPE_KEY)
            .commit();
    if (!cleared) {
      throw new IllegalStateException("failed to clear ngrok OAuth tokens");
    }
  }
}
