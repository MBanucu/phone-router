package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/** OAuth quota source: refreshes short-lived access tokens and fetches ngrok MCP usage. */
public final class OAuthQuotaSource implements QuotaSource {
  /** Exchanges a stored refresh token for fresh OAuth credentials. */
  public interface Refresher {
    OAuthTokens refresh(OAuthTokens current) throws IOException;
  }

  /** Fetches account usage/limits for an OAuth access token. */
  public interface Fetcher {
    NgrokAccountUsage fetch(String accessToken) throws IOException;
  }

  private final OAuthTokenStore tokens;
  private final Refresher refresher;
  private final Fetcher fetcher;
  private final LongSupplier clock;
  private final long refreshSkewMillis;
  private final Object refreshLock = new Object();

  public OAuthQuotaSource(
      OAuthTokenStore tokens, Refresher refresher, Fetcher fetcher, LongSupplier clock) {
    this(tokens, refresher, fetcher, clock, NgrokOAuthClient.REFRESH_SKEW_MILLIS);
  }

  public OAuthQuotaSource(
      OAuthTokenStore tokens,
      Refresher refresher,
      Fetcher fetcher,
      LongSupplier clock,
      long refreshSkewMillis) {
    this.tokens = Objects.requireNonNull(tokens, "tokens");
    this.refresher = Objects.requireNonNull(refresher, "refresher");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    this.clock = Objects.requireNonNull(clock, "clock");
    if (refreshSkewMillis < 0) {
      throw new IllegalArgumentException("refreshSkewMillis must not be negative");
    }
    this.refreshSkewMillis = refreshSkewMillis;
  }

  @Override
  public Kind kind() {
    return Kind.OAUTH;
  }

  @Override
  public boolean configured() {
    try {
      return readStored().isPresent();
    } catch (IOException | RuntimeException unavailable) {
      return false;
    }
  }

  @Override
  public QuotaReading read() throws IOException {
    OAuthTokens initial =
        readStored().orElseThrow(() -> new IOException("ngrok OAuth is not configured"));
    OAuthTokens active = ensureFresh(initial, false);
    NgrokAccountUsage usage;
    try {
      usage = fetcher.fetch(active.accessToken());
    } catch (NgrokMcpAuthException unauthorized) {
      OAuthTokens refreshed = ensureFresh(active, true);
      usage = fetcher.fetch(refreshed.accessToken());
      active = refreshed;
    }
    requireUnchanged(active, "during fetch");
    return QuotaReading.account(Kind.OAUTH, usage);
  }

  private OAuthTokens ensureFresh(OAuthTokens current, boolean force) throws IOException {
    if (!force && !current.accessExpired(clock.getAsLong(), refreshSkewMillis)) {
      return current;
    }
    synchronized (refreshLock) {
      OAuthTokens latest =
          readStored().orElseThrow(() -> new IOException("ngrok OAuth credentials were cleared"));
      boolean latestExpired = latest.accessExpired(clock.getAsLong(), refreshSkewMillis);
      if (!latestExpired && (!latest.equals(current) || !force)) {
        return latest;
      }
      OAuthTokens refreshed;
      try {
        refreshed = refresher.refresh(latest);
      } catch (NgrokOAuthException rejected) {
        if (refreshRejected(rejected)) {
          clearIfUnchanged(latest);
        }
        throw rejected;
      }
      requireUnchanged(latest, "during refresh");
      try {
        tokens.save(refreshed);
      } catch (RuntimeException failure) {
        throw new IOException("failed to save refreshed ngrok OAuth tokens", failure);
      }
      return readStored()
          .orElseThrow(() -> new IOException("ngrok OAuth credentials were cleared"));
    }
  }

  private void clearIfUnchanged(OAuthTokens expected) throws IOException {
    Optional<OAuthTokens> stored = readStored();
    if (stored.isPresent() && stored.get().equals(expected)) {
      try {
        tokens.clear();
      } catch (RuntimeException failure) {
        throw new IOException("failed to clear ngrok OAuth tokens", failure);
      }
    }
  }

  private void requireUnchanged(OAuthTokens expected, String phase) throws IOException {
    Optional<OAuthTokens> stored = readStored();
    if (stored.isEmpty() || !stored.get().equals(expected)) {
      throw new IOException("ngrok OAuth credentials changed " + phase);
    }
  }

  private Optional<OAuthTokens> readStored() throws IOException {
    Optional<OAuthTokens> stored;
    try {
      stored = tokens.read();
    } catch (RuntimeException failure) {
      throw new IOException("failed to read ngrok OAuth tokens", failure);
    }
    return stored == null ? Optional.empty() : stored;
  }

  private static boolean refreshRejected(NgrokOAuthException rejected) {
    String code = rejected.errorCode();
    return "invalid_grant".equals(code) || "invalid_token".equals(code);
  }
}
