package dev.mbanucu.phonerouter.core.ngrok;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Directory-side monthly ngrok control-plane usage counter with persist-on-flush and UTC month
 * rollover. Counters live in memory under a short lock; persistence I/O runs outside the lock.
 */
public final class NgrokQuotaTracker {
  /** Persistence port for the current UTC month and counters. */
  public interface Store {
    Optional<StoredUsage> load();

    void persist(StoredUsage usage);
  }

  /** Persisted month bucket using an ISO {@code YYYY-MM} month key. */
  public record StoredUsage(String month, long requests, long bytes) {
    public StoredUsage {
      Objects.requireNonNull(month, "month");
      try {
        YearMonth.parse(month);
      } catch (DateTimeParseException error) {
        throw new IllegalArgumentException("month must be YYYY-MM: " + month, error);
      }
      if (requests < 0) {
        throw new IllegalArgumentException("requests must not be negative: " + requests);
      }
      if (bytes < 0) {
        throw new IllegalArgumentException("bytes must not be negative: " + bytes);
      }
    }
  }

  private final Store store;
  private final LongSupplier clock;
  private final Object lock = new Object();
  private String month;
  private long requests;
  private long bytes;
  private boolean dirty;

  public NgrokQuotaTracker(Store store, LongSupplier clock) {
    this.store = Objects.requireNonNull(store, "store");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.month = monthOf(clock.getAsLong());
    Optional<StoredUsage> stored = this.store.load();
    if (stored.isPresent() && month.equals(stored.get().month())) {
      requests = stored.get().requests();
      bytes = stored.get().bytes();
    } else {
      dirty = stored.isPresent();
    }
  }

  /** Counts one ngrok control-plane request and its request plus response bytes. */
  public void record(long requestBytes, long responseBytes) {
    if (requestBytes < 0) {
      throw new IllegalArgumentException("requestBytes must not be negative: " + requestBytes);
    }
    if (responseBytes < 0) {
      throw new IllegalArgumentException("responseBytes must not be negative: " + responseBytes);
    }
    synchronized (lock) {
      rollMonthLocked();
      requests = Math.addExact(requests, 1L);
      bytes = Math.addExact(bytes, Math.addExact(requestBytes, responseBytes));
      dirty = true;
    }
  }

  /** Counts one ngrok control-plane request. */
  public void recordRequest() {
    synchronized (lock) {
      rollMonthLocked();
      requests = Math.addExact(requests, 1L);
      dirty = true;
    }
  }

  /** Adds raw connection bytes to this month's usage when count is positive. */
  public void recordBytes(long count) {
    if (count < 0) {
      throw new IllegalArgumentException("count must not be negative: " + count);
    }
    if (count == 0) {
      return;
    }
    synchronized (lock) {
      rollMonthLocked();
      bytes = Math.addExact(bytes, count);
      dirty = true;
    }
  }

  public NgrokQuotaSnapshot snapshot() {
    synchronized (lock) {
      rollMonthLocked();
      return new NgrokQuotaSnapshot(requests, bytes);
    }
  }

  /** Persists changed counters and returns the current snapshot; unchanged flushes do not write. */
  public NgrokQuotaSnapshot flush() {
    StoredUsage toPersist;
    NgrokQuotaSnapshot snapshot;
    synchronized (lock) {
      rollMonthLocked();
      snapshot = new NgrokQuotaSnapshot(requests, bytes);
      if (!dirty) {
        return snapshot;
      }
      toPersist = new StoredUsage(month, requests, bytes);
      dirty = false;
    }
    try {
      store.persist(toPersist);
    } catch (RuntimeException error) {
      synchronized (lock) {
        if (month.equals(toPersist.month())
            && requests == toPersist.requests()
            && bytes == toPersist.bytes()) {
          dirty = true;
        }
      }
      throw error;
    }
    return snapshot;
  }

  private void rollMonthLocked() {
    String current = monthOf(clock.getAsLong());
    if (!current.equals(month)) {
      month = current;
      requests = 0L;
      bytes = 0L;
      dirty = true;
    }
  }

  static String monthOf(long epochMillis) {
    if (epochMillis < 0) {
      throw new IllegalArgumentException("clock must not be negative: " + epochMillis);
    }
    return YearMonth.from(Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC)).toString();
  }
}
