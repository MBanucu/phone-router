package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import java.util.Locale;
import java.util.Objects;

/** Android-free Status ngrok quota meter: requests and bytes against free monthly limits. */
public final class NgrokQuotaViewModel {
  private static final int METER_SCALE = 10_000;
  private static final long BYTES_PER_KB = 1_000L;
  private static final long BYTES_PER_MB = 1_000_000L;
  private static final long BYTES_PER_GB = 1_000_000_000L;

  private NgrokQuotaSnapshot snapshot = NgrokQuotaSnapshot.empty();

  public void replace(NgrokQuotaSnapshot updated) {
    snapshot = Objects.requireNonNull(updated, "updated");
  }

  public String view() {
    return "Requests: "
        + formatCount(snapshot.requests())
        + " / "
        + formatCount(NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT)
        + "\nBytes: "
        + formatBytes(snapshot.bytes())
        + " / 1 GB"
        + "\nStatus: "
        + status();
  }

  public int requestPermille() {
    return permille(snapshot.requests(), NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT);
  }

  public int bytePermille() {
    return permille(snapshot.bytes(), NgrokQuotaSnapshot.MONTHLY_BYTE_LIMIT);
  }

  private String status() {
    boolean requests = snapshot.requestsExhausted();
    boolean bytes = snapshot.bytesExhausted();
    if (!requests && !bytes) {
      return "within quota";
    }
    if (requests && bytes) {
      return "limit reached (requests, bytes)";
    }
    return requests ? "limit reached (requests)" : "limit reached (bytes)";
  }

  private static int permille(long used, long limit) {
    double fraction = Math.min(1.0, (double) used / (double) limit);
    return (int) Math.round(fraction * METER_SCALE);
  }

  private static String formatCount(long count) {
    return String.format(Locale.ROOT, "%,d", count);
  }

  private static String formatBytes(long bytes) {
    if (bytes < BYTES_PER_KB) {
      return bytes + " B";
    }
    if (bytes < BYTES_PER_MB) {
      return String.format(Locale.ROOT, "%.1f KB", (double) bytes / BYTES_PER_KB);
    }
    if (bytes < BYTES_PER_GB) {
      return String.format(Locale.ROOT, "%.1f MB", (double) bytes / BYTES_PER_MB);
    }
    return String.format(Locale.ROOT, "%.1f GB", (double) bytes / BYTES_PER_GB);
  }
}
