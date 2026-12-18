package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runs the selected QuotaSource chain, caches the last successful account fetch with timestamp, and
 * publishes labeled live/cached/local fallback state. I/O runs outside the state lock.
 */
public final class NgrokQuotaMonitor {
  private static final Logger LOGGER = Logger.getLogger(NgrokQuotaMonitor.class.getName());

  /** Persists the last successful account fetch with its source kind and timestamp. */
  public interface CacheStore {
    Optional<CachedUsage> load();

    void persist(CachedUsage cached);
  }

  /** Receives every meter state change for the shared app state store. */
  public interface Publisher {
    void publish(NgrokQuotaMeter meter);
  }

  public record CachedUsage(QuotaSource.Kind kind, NgrokAccountUsage usage, long fetchedAtMillis) {
    public CachedUsage {
      Objects.requireNonNull(kind, "kind");
      Objects.requireNonNull(usage, "usage");
      if (kind == QuotaSource.Kind.LOCAL) {
        throw new IllegalArgumentException("cache requires an account source");
      }
      if (fetchedAtMillis < 0) {
        throw new IllegalArgumentException("fetchedAtMillis must not be negative");
      }
    }
  }

  private final CacheStore cache;
  private final Publisher publisher;
  private final LongSupplier clock;
  private final Object lock = new Object();
  private volatile QuotaSourceChain chain;
  private NgrokQuotaSnapshot local = NgrokQuotaSnapshot.empty();
  private Optional<CachedUsage> cached = Optional.empty();
  private NgrokQuotaMeter current =
      NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);

  public NgrokQuotaMonitor(
      QuotaSourceChain chain, CacheStore cache, Publisher publisher, LongSupplier clock) {
    this.chain = Objects.requireNonNull(chain, "chain");
    this.cache = Objects.requireNonNull(cache, "cache");
    this.publisher = Objects.requireNonNull(publisher, "publisher");
    this.clock = Objects.requireNonNull(clock, "clock");
    try {
      Optional<CachedUsage> loaded = cache.load();
      cached = loaded == null ? Optional.empty() : loaded;
    } catch (RuntimeException error) {
      LOGGER.log(Level.WARNING, "failed to load cached ngrok account quota", error);
      cached = Optional.empty();
    }
  }

  public NgrokQuotaMeter current() {
    synchronized (lock) {
      return current;
    }
  }

  /** Switches the active fallback chain after a Settings source-selection change. */
  public void setChain(QuotaSourceChain updated) {
    chain = Objects.requireNonNull(updated, "updated");
  }

  /** True when the active chain has a configured non-local source to fetch. */
  public boolean remoteConfigured() {
    return chain.hasConfiguredAccountSource();
  }

  /** True when the active chain's selected source order uses local counting directly. */
  public boolean localSelected() {
    return chain.selection() == QuotaSourceSelection.LOCAL;
  }

  /** Publishes the latest local directory count while preserving account data when still valid. */
  public NgrokQuotaMeter updateLocal(NgrokQuotaSnapshot updated) {
    Objects.requireNonNull(updated, "updated");
    QuotaSourceChain activeChain = chain;
    long now = clock.getAsLong();
    NgrokQuotaMeter meter;
    synchronized (lock) {
      local = updated;
      meter = meterWithLocalLocked(activeChain, now);
      current = meter;
    }
    publish(meter);
    return meter;
  }

  /** Reads the fallback chain; falls back to same-month cache or labeled local counting. */
  public NgrokQuotaMeter refreshRemote() {
    QuotaSourceChain activeChain = chain;
    QuotaSourceChain.Result result;
    try {
      result = activeChain.read();
    } catch (IOException | RuntimeException unavailable) {
      return publishLocalFallback(activeChain, true, clock.getAsLong());
    }
    if (chain != activeChain) {
      return current();
    }
    QuotaReading reading = result.reading();
    long now = clock.getAsLong();
    if (reading.kind() == QuotaSource.Kind.LOCAL) {
      return publishLocalFallback(activeChain, result.accountFailure(), now);
    }
    NgrokAccountUsage usage =
        reading
            .accountUsage()
            .orElseThrow(() -> new IllegalStateException("account reading missing usage"));
    CachedUsage fresh = new CachedUsage(reading.kind(), usage, now);
    try {
      cache.persist(fresh);
    } catch (RuntimeException error) {
      LOGGER.log(Level.WARNING, "failed to persist ngrok quota cache", error);
    }
    NgrokQuotaMeter meter;
    synchronized (lock) {
      cached = Optional.of(fresh);
      meter =
          new NgrokQuotaMeter(
              local, Optional.of(usage), Optional.of(now), accountSource(reading.kind(), false));
      current = meter;
    }
    publish(meter);
    return meter;
  }

  private NgrokQuotaMeter meterWithLocalLocked(QuotaSourceChain activeChain, long now) {
    if (activeChain.selection() == QuotaSourceSelection.LOCAL) {
      return NgrokQuotaMeter.local(local, NgrokQuotaMeter.Source.LOCAL_SELECTED);
    }
    if (!activeChain.hasConfiguredAccountSource()) {
      return NgrokQuotaMeter.local(local, NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
    }
    boolean accountCurrent =
        current.source().isAccountSource()
            && current.accountUsage().isPresent()
            && current.fetchedAtMillis().isPresent()
            && sameUtcMonth(current.fetchedAtMillis().get(), now);
    if (accountCurrent) {
      return new NgrokQuotaMeter(
          local, current.accountUsage(), current.fetchedAtMillis(), current.source());
    }
    return NgrokQuotaMeter.local(local, NgrokQuotaMeter.Source.LOCAL_OFFLINE);
  }

  private NgrokQuotaMeter publishLocalFallback(
      QuotaSourceChain activeChain, boolean accountFailure, long now) {
    NgrokQuotaMeter meter;
    synchronized (lock) {
      if (activeChain.selection() == QuotaSourceSelection.LOCAL) {
        meter = NgrokQuotaMeter.local(local, NgrokQuotaMeter.Source.LOCAL_SELECTED);
      } else if (accountFailure && activeChain.hasConfiguredAccountSource()) {
        CachedUsage validCache =
            cached.filter(entry -> sameUtcMonth(entry.fetchedAtMillis(), now)).orElse(null);
        if (validCache != null) {
          meter =
              new NgrokQuotaMeter(
                  local,
                  Optional.of(validCache.usage()),
                  Optional.of(validCache.fetchedAtMillis()),
                  accountSource(validCache.kind(), true));
        } else {
          meter = NgrokQuotaMeter.local(local, NgrokQuotaMeter.Source.LOCAL_OFFLINE);
        }
      } else {
        meter = NgrokQuotaMeter.local(local, NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
      }
      current = meter;
    }
    publish(meter);
    return meter;
  }

  private static NgrokQuotaMeter.Source accountSource(QuotaSource.Kind kind, boolean cachedFlag) {
    return switch (kind) {
      case OAUTH -> cachedFlag ? NgrokQuotaMeter.Source.CACHED_OAUTH : NgrokQuotaMeter.Source.OAUTH;
      case SCOPED_PAT ->
          cachedFlag ? NgrokQuotaMeter.Source.CACHED_SCOPED_PAT : NgrokQuotaMeter.Source.SCOPED_PAT;
      case LOCAL -> throw new IllegalArgumentException("local source has no account meter");
    };
  }

  private static boolean sameUtcMonth(long left, long right) {
    try {
      return NgrokQuotaTracker.monthOf(left).equals(NgrokQuotaTracker.monthOf(right));
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  private void publish(NgrokQuotaMeter meter) {
    publisher.publish(meter);
  }
}
