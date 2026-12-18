package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Android-free Status ngrok quota meter: labeled quota source or local-count fallback. */
public final class NgrokQuotaViewModel {
  private static final int METER_SCALE = 10_000;
  private static final long BYTES_PER_KB = 1_000L;
  private static final long BYTES_PER_MB = 1_000_000L;
  private static final long BYTES_PER_GB = 1_000_000_000L;
  private static final long KIB = 1_024L;
  private static final long MIB = 1_048_576L;
  private static final long GIB = 1_073_741_824L;
  private static final DateTimeFormatter FETCHED_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC);

  private NgrokQuotaMeter meter =
      NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);

  public void replace(NgrokQuotaMeter updated) {
    meter = Objects.requireNonNull(updated, "updated");
  }

  public String sourceLine() {
    return "Source: " + sourceLabel();
  }

  public String summaryText() {
    StringBuilder text = new StringBuilder("Status: ").append(statusText());
    meter.fetchError().ifPresent(error -> text.append("\nFetch error: ").append(error));
    return text.toString();
  }

  public List<NgrokQuotaMetric> metrics(long now) {
    requireNow(now);
    List<NgrokQuotaMetric> rows = new ArrayList<>();
    rows.add(
        new NgrokQuotaMetric("Requests", requestText(), requestPercentText(), requestPermille()));
    rows.add(new NgrokQuotaMetric("Bytes", byteText(), bytePercentText(), bytePermille()));
    if (meter.accountUsage().isPresent()) {
      rows.add(new NgrokQuotaMetric("TCP", tcpText(), tcpPercentText(), tcpPermille()));
    } else {
      rows.add(new NgrokQuotaMetric("TCP", "not tracked", "", 0));
    }
    rows.add(
        new NgrokQuotaMetric(
            "Period", periodText(now), periodPercentText(now), periodPermille(now)));
    return List.copyOf(rows);
  }

  public String periodPercentText(long now) {
    requireNow(now);
    return percentText(periodElapsedMillis(now), periodLengthMillis(now));
  }

  public int periodPermille(long now) {
    requireNow(now);
    return permille(periodElapsedMillis(now), periodLengthMillis(now));
  }

  public String periodText(long now) {
    requireNow(now);
    String reset = "resets on the 1st (UTC)";
    if (meter.accountUsage().isPresent()) {
      return reset;
    }
    return "counted locally since " + billingMonth(now).atDay(1) + " \u00b7 " + reset;
  }

  private static YearMonth billingMonth(long now) {
    return YearMonth.from(Instant.ofEpochMilli(now).atOffset(ZoneOffset.UTC));
  }

  private static long periodElapsedMillis(long now) {
    return Math.max(0L, now - periodStartMillis(billingMonth(now)));
  }

  private static long periodLengthMillis(long now) {
    YearMonth month = billingMonth(now);
    long end = periodStartMillis(month.plusMonths(1));
    return end - periodStartMillis(month);
  }

  private static long periodStartMillis(YearMonth month) {
    return month.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli();
  }

  public String requestPercentText() {
    if (meter.accountUsage().isPresent()) {
      NgrokAccountUsage usage = meter.accountUsage().get();
      return percentText(usage.httpRequests(), usage.httpRequestLimit());
    }
    return percentText(meter.localCount().requests(), NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT);
  }

  public String bytePercentText() {
    if (meter.accountUsage().isPresent()) {
      NgrokAccountUsage usage = meter.accountUsage().get();
      return percentText(usage.bytesOut(), usage.byteLimit());
    }
    return percentText(meter.localCount().bytes(), NgrokQuotaSnapshot.MONTHLY_BYTE_LIMIT);
  }

  public String tcpPercentText() {
    if (meter.accountUsage().isEmpty()) {
      return percentText(0L, 1L);
    }
    NgrokAccountUsage usage = meter.accountUsage().get();
    return percentText(usage.tcpConnections(), usage.tcpConnectionLimit());
  }

  public String sourceLabel() {
    if (meter.accountUsage().isPresent()) {
      String timestamp =
          FETCHED_FORMAT.format(Instant.ofEpochMilli(meter.fetchedAtMillis().orElseThrow()));
      return accountSourceLabel(meter.source()) + " \u00b7 fetched " + timestamp;
    }
    return localSourceLabel(meter.source());
  }

  public String requestText() {
    if (meter.accountUsage().isPresent()) {
      NgrokAccountUsage usage = meter.accountUsage().get();
      return formatCount(usage.httpRequests()) + " / " + formatCount(usage.httpRequestLimit());
    }
    NgrokQuotaSnapshot local = meter.localCount();
    return formatCount(local.requests())
        + " / "
        + formatCount(NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT);
  }

  public String byteText() {
    if (meter.accountUsage().isPresent()) {
      NgrokAccountUsage usage = meter.accountUsage().get();
      return formatAccountBytes(usage.bytesOut()) + " / " + formatAccountBytes(usage.byteLimit());
    }
    return formatBytes(meter.localCount().bytes()) + " / 1 GB";
  }

  public String tcpText() {
    if (meter.accountUsage().isEmpty()) {
      return "not tracked";
    }
    NgrokAccountUsage usage = meter.accountUsage().get();
    return formatCount(usage.tcpConnections()) + " / " + formatCount(usage.tcpConnectionLimit());
  }

  public String statusText() {
    if (meter.accountUsage().isPresent()) {
      return accountStatus(meter.accountUsage().get());
    }
    return localStatus(meter.localCount());
  }

  public String compactUsage() {
    return "Requests " + requestText() + " \u00b7 Bytes " + byteText();
  }

  public int requestPermille() {
    if (meter.accountUsage().isPresent()) {
      NgrokAccountUsage usage = meter.accountUsage().get();
      return permille(usage.httpRequests(), usage.httpRequestLimit());
    }
    return permille(meter.localCount().requests(), NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT);
  }

  public int bytePermille() {
    if (meter.accountUsage().isPresent()) {
      NgrokAccountUsage usage = meter.accountUsage().get();
      return permille(usage.bytesOut(), usage.byteLimit());
    }
    return permille(meter.localCount().bytes(), NgrokQuotaSnapshot.MONTHLY_BYTE_LIMIT);
  }

  public int tcpPermille() {
    if (meter.accountUsage().isEmpty()) {
      return 0;
    }
    NgrokAccountUsage usage = meter.accountUsage().get();
    return permille(usage.tcpConnections(), usage.tcpConnectionLimit());
  }

  private static String accountSourceLabel(NgrokQuotaMeter.Source source) {
    return switch (source) {
      case OAUTH -> "ngrok account (OAuth)";
      case CACHED_OAUTH -> "cached ngrok account (OAuth)";
      case SCOPED_PAT -> "ngrok account (scoped PAT)";
      case CACHED_SCOPED_PAT -> "cached ngrok account (scoped PAT)";
      default -> throw new IllegalArgumentException("not an account source: " + source);
    };
  }

  private static String localSourceLabel(NgrokQuotaMeter.Source source) {
    return switch (source) {
      case LOCAL_SELECTED -> "local count (selected)";
      case LOCAL_NO_TOKEN -> "local count (no token)";
      case LOCAL_OFFLINE -> "local count (offline)";
      default -> throw new IllegalArgumentException("not a local source: " + source);
    };
  }

  private static String accountStatus(NgrokAccountUsage usage) {
    List<String> exhausted = new ArrayList<>();
    if (usage.requestsExhausted()) {
      exhausted.add("requests");
    }
    if (usage.bytesExhausted()) {
      exhausted.add("bytes");
    }
    if (usage.tcpExhausted()) {
      exhausted.add("tcp");
    }
    return exhausted.isEmpty()
        ? "within quota"
        : "limit reached (" + String.join(", ", exhausted) + ")";
  }

  private static String localStatus(NgrokQuotaSnapshot local) {
    boolean requests = local.requestsExhausted();
    boolean bytes = local.bytesExhausted();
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

  private static String percentText(long used, long limit) {
    if (limit <= 0L || used <= 0L) {
      return "0.00%";
    }
    double percent = Math.min(100.0, (double) used / (double) limit * 100.0);
    if (percent < 0.01) {
      return "<0.01%";
    }
    return String.format(Locale.ROOT, "%.2f%%", percent);
  }

  private static void requireNow(long now) {
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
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

  private static String formatAccountBytes(long bytes) {
    if (bytes < KIB) {
      return bytes + " B";
    }
    double value;
    String unit;
    if (bytes < MIB) {
      value = (double) bytes / KIB;
      unit = "KiB";
    } else if (bytes < GIB) {
      value = (double) bytes / MIB;
      unit = "MiB";
    } else {
      value = (double) bytes / GIB;
      unit = "GiB";
    }
    String text = String.format(Locale.ROOT, "%.2f", value);
    while (text.endsWith("0")) {
      text = text.substring(0, text.length() - 1);
    }
    if (text.endsWith(".")) {
      text = text.substring(0, text.length() - 1);
    }
    return text + " " + unit;
  }
}
