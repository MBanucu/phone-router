package dev.mbanucu.phonerouter.core.ngrok;

/** Immutable directory-counted ngrok control-plane usage against free monthly limits. */
public record NgrokQuotaSnapshot(long requests, long bytes) {
  public static final long MONTHLY_REQUEST_LIMIT = 20_000L;
  public static final long MONTHLY_BYTE_LIMIT = 1_000_000_000L;
  private static final NgrokQuotaSnapshot EMPTY = new NgrokQuotaSnapshot(0L, 0L);

  public NgrokQuotaSnapshot {
    if (requests < 0) {
      throw new IllegalArgumentException("requests must not be negative: " + requests);
    }
    if (bytes < 0) {
      throw new IllegalArgumentException("bytes must not be negative: " + bytes);
    }
  }

  public static NgrokQuotaSnapshot empty() {
    return EMPTY;
  }

  public boolean requestsExhausted() {
    return requests >= MONTHLY_REQUEST_LIMIT;
  }

  public boolean bytesExhausted() {
    return bytes >= MONTHLY_BYTE_LIMIT;
  }

  public boolean withinQuota() {
    return !requestsExhausted() && !bytesExhausted();
  }
}
