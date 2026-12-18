package dev.mbanucu.phonerouter;

import android.content.Context;
import android.content.SharedPreferences;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMonitor;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSource;
import java.util.Objects;
import java.util.Optional;

/** Persists the last successful ngrok MCP account fetch (source, usage, timestamp). */
final class NgrokQuotaCacheStore implements NgrokQuotaMonitor.CacheStore {
  private final SharedPreferences preferences;

  NgrokQuotaCacheStore(Context context) {
    preferences =
        Objects.requireNonNull(context, "context")
            .getSharedPreferences(ServerSettings.PREFERENCES_NAME, Context.MODE_PRIVATE);
  }

  @Override
  public Optional<NgrokQuotaMonitor.CachedUsage> load() {
    String source = preferences.getString(ServerSettings.NGROK_CACHE_SOURCE_KEY, "");
    long fetchedAt = preferences.getLong(ServerSettings.NGROK_CACHE_FETCHED_AT_KEY, -1L);
    long httpRequests = preferences.getLong(ServerSettings.NGROK_CACHE_HTTP_REQUESTS_KEY, -1L);
    long httpLimit = preferences.getLong(ServerSettings.NGROK_CACHE_HTTP_LIMIT_KEY, -1L);
    long bytesOut = preferences.getLong(ServerSettings.NGROK_CACHE_BYTES_OUT_KEY, -1L);
    long byteLimit = preferences.getLong(ServerSettings.NGROK_CACHE_BYTE_LIMIT_KEY, -1L);
    long tcpConnections = preferences.getLong(ServerSettings.NGROK_CACHE_TCP_CONNECTIONS_KEY, -1L);
    long tcpLimit = preferences.getLong(ServerSettings.NGROK_CACHE_TCP_LIMIT_KEY, -1L);
    if (source == null
        || source.isBlank()
        || fetchedAt <= 0
        || httpRequests < 0
        || httpLimit <= 0
        || bytesOut < 0
        || byteLimit <= 0
        || tcpConnections < 0
        || tcpLimit <= 0) {
      return Optional.empty();
    }
    try {
      QuotaSource.Kind kind = QuotaSource.Kind.fromWire(source);
      NgrokAccountUsage usage =
          new NgrokAccountUsage(
              httpRequests, httpLimit, bytesOut, byteLimit, tcpConnections, tcpLimit);
      return Optional.of(new NgrokQuotaMonitor.CachedUsage(kind, usage, fetchedAt));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  @Override
  public void persist(NgrokQuotaMonitor.CachedUsage cached) {
    Objects.requireNonNull(cached, "cached");
    NgrokAccountUsage usage = cached.usage();
    boolean persisted =
        preferences
            .edit()
            .putString(ServerSettings.NGROK_CACHE_SOURCE_KEY, cached.kind().wireValue())
            .putLong(ServerSettings.NGROK_CACHE_HTTP_REQUESTS_KEY, usage.httpRequests())
            .putLong(ServerSettings.NGROK_CACHE_HTTP_LIMIT_KEY, usage.httpRequestLimit())
            .putLong(ServerSettings.NGROK_CACHE_BYTES_OUT_KEY, usage.bytesOut())
            .putLong(ServerSettings.NGROK_CACHE_BYTE_LIMIT_KEY, usage.byteLimit())
            .putLong(ServerSettings.NGROK_CACHE_TCP_CONNECTIONS_KEY, usage.tcpConnections())
            .putLong(ServerSettings.NGROK_CACHE_TCP_LIMIT_KEY, usage.tcpConnectionLimit())
            .putLong(ServerSettings.NGROK_CACHE_FETCHED_AT_KEY, cached.fetchedAtMillis())
            .commit();
    if (!persisted) {
      throw new IllegalStateException("failed to persist ngrok MCP quota cache");
    }
  }

  void clear() {
    boolean cleared =
        preferences
            .edit()
            .remove(ServerSettings.NGROK_CACHE_SOURCE_KEY)
            .remove(ServerSettings.NGROK_CACHE_HTTP_REQUESTS_KEY)
            .remove(ServerSettings.NGROK_CACHE_HTTP_LIMIT_KEY)
            .remove(ServerSettings.NGROK_CACHE_BYTES_OUT_KEY)
            .remove(ServerSettings.NGROK_CACHE_BYTE_LIMIT_KEY)
            .remove(ServerSettings.NGROK_CACHE_TCP_CONNECTIONS_KEY)
            .remove(ServerSettings.NGROK_CACHE_TCP_LIMIT_KEY)
            .remove(ServerSettings.NGROK_CACHE_FETCHED_AT_KEY)
            .commit();
    if (!cleared) {
      throw new IllegalStateException("failed to clear ngrok MCP quota cache");
    }
  }
}
