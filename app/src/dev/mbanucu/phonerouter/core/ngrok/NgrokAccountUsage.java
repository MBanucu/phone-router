package dev.mbanucu.phonerouter.core.ngrok;

/** Account-level ngrok usage and plan limits for the current billing cycle. */
public record NgrokAccountUsage(
    long httpRequests,
    long httpRequestLimit,
    long bytesOut,
    long byteLimit,
    long tcpConnections,
    long tcpConnectionLimit) {
  public static final long DEFAULT_TCP_CONNECTION_LIMIT = 5_000L;

  public NgrokAccountUsage {
    requireNonNegative("httpRequests", httpRequests);
    requirePositive("httpRequestLimit", httpRequestLimit);
    requireNonNegative("bytesOut", bytesOut);
    requirePositive("byteLimit", byteLimit);
    requireNonNegative("tcpConnections", tcpConnections);
    requirePositive("tcpConnectionLimit", tcpConnectionLimit);
  }

  public boolean requestsExhausted() {
    return httpRequests >= httpRequestLimit;
  }

  public boolean bytesExhausted() {
    return bytesOut >= byteLimit;
  }

  public boolean tcpExhausted() {
    return tcpConnections >= tcpConnectionLimit;
  }

  public boolean withinQuota() {
    return !requestsExhausted() && !bytesExhausted() && !tcpExhausted();
  }

  private static void requireNonNegative(String name, long value) {
    if (value < 0) {
      throw new IllegalArgumentException(name + " must not be negative: " + value);
    }
  }

  private static void requirePositive(String name, long value) {
    if (value <= 0) {
      throw new IllegalArgumentException(name + " must be positive: " + value);
    }
  }
}
