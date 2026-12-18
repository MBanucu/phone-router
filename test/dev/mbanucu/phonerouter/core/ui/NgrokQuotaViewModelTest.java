package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import java.time.Instant;
import java.util.List;

/** JVM tests for the Android-free Status ngrok quota meter. */
public final class NgrokQuotaViewModelTest {
  private static final long FETCHED_AT = Instant.parse("2026-12-18T19:42:00Z").toEpochMilli();
  private static final long NOW = Instant.parse("2026-12-18T20:11:00Z").toEpochMilli();

  public static void main(String[] args) {
    sourceAndStatusOmitMetricLines();
    rendersZeroLocalUsageWithinQuotaAndEmptyMeters();
    rendersLocalPartialUsageAndMetricRows();
    showsLocalLimitReachedAndClampsMeters();
    formatsLocalByteUnits();
    rendersAccountUsageLimitsTcpAndFetchedTimestamp();
    rendersCachedAccountUsageWithTimestamp();
    rendersAccountExhaustionAndMetersAgainstAccountLimits();
    labelsLocalOfflineFallback();
    labelsLocalSelectedFallback();
    rendersFetchErrorAlongsideFallbackAndCachedMeters();
    labelsOAuthSources();
    formatsPercentLabelsResetDateAndLocalPeriod();
    periodRowTracksElapsedBillingMonth();
    rejectsNullMeterAndInvalidMetric();
    System.out.println("PASS NgrokQuotaViewModelTest");
  }

  private static void sourceAndStatusOmitMetricLines() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();

    assertEquals("Source: local count (no token)", viewModel.sourceLine());
    assertEquals("Status: within quota", viewModel.summaryText());
    assertNotContains(viewModel.sourceLine(), "Requests");
    assertNotContains(viewModel.summaryText(), "Requests");
    assertNotContains(viewModel.summaryText(), "Bytes");
    assertNotContains(viewModel.summaryText(), "TCP");
    assertNotContains(viewModel.summaryText(), "Period");
  }

  private static void rendersZeroLocalUsageWithinQuotaAndEmptyMeters() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();

    List<NgrokQuotaMetric> metrics = viewModel.metrics(NOW);

    assertEquals(4, metrics.size());
    assertEquals(new NgrokQuotaMetric("Requests", "0 / 20,000", "0.00%", 0), metrics.get(0));
    assertEquals("Requests 0 / 20,000 \u00b7 0.00%", metrics.get(0).text());
    assertEquals(new NgrokQuotaMetric("Bytes", "0 B / 1 GB", "0.00%", 0), metrics.get(1));
    assertEquals(new NgrokQuotaMetric("TCP", "not tracked", "", 0), metrics.get(2));
    assertEquals("TCP not tracked", metrics.get(2).text());
    assertEquals(
        new NgrokQuotaMetric(
            "Period",
            "counted locally since 2026-12-01 \u00b7 resets on the 1st (UTC)",
            "57.55%",
            5_755),
        metrics.get(3));
    assertEquals(0, viewModel.requestPermille());
    assertEquals(0, viewModel.bytePermille());
    assertEquals(0, viewModel.tcpPermille());
  }

  private static void rendersLocalPartialUsageAndMetricRows() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(1_000L, 500_000_000L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));

    List<NgrokQuotaMetric> metrics = viewModel.metrics(NOW);

    assertEquals(new NgrokQuotaMetric("Requests", "1,000 / 20,000", "5.00%", 500), metrics.get(0));
    assertEquals(new NgrokQuotaMetric("Bytes", "500.0 MB / 1 GB", "50.00%", 5_000), metrics.get(1));
    assertEquals(new NgrokQuotaMetric("TCP", "not tracked", "", 0), metrics.get(2));
    assertEquals(500, viewModel.requestPermille());
    assertEquals(5_000, viewModel.bytePermille());
    assertEquals(0, viewModel.tcpPermille());
  }

  private static void showsLocalLimitReachedAndClampsMeters() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(20_000L, 0L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Status: limit reached (requests)", lastLine(viewModel.summaryText()));
    assertEquals(10_000, viewModel.requestPermille());

    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(0L, 1_000_000_000L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Status: limit reached (bytes)", lastLine(viewModel.summaryText()));
    assertEquals(10_000, viewModel.bytePermille());

    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(30_000L, 2_000_000_000L),
            NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Status: limit reached (requests, bytes)", lastLine(viewModel.summaryText()));
    assertEquals(10_000, viewModel.requestPermille());
    assertEquals(10_000, viewModel.bytePermille());
  }

  private static void formatsLocalByteUnits() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(0L, 999L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Bytes 999 B / 1 GB \u00b7 <0.01%", viewModel.metrics(NOW).get(1).text());
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(0L, 1_500L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Bytes 1.5 KB / 1 GB \u00b7 <0.01%", viewModel.metrics(NOW).get(1).text());
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(0L, 2_500_000_000L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Bytes 2.5 GB / 1 GB \u00b7 100.00%", viewModel.metrics(NOW).get(1).text());
  }

  private static void rendersAccountUsageLimitsTcpAndFetchedTimestamp() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.SCOPED_PAT));

    assertEquals(
        "Source: ngrok account (scoped PAT) \u00b7 fetched 2026-12-18 19:42 UTC",
        viewModel.sourceLine());
    assertEquals("Status: within quota", viewModel.summaryText());
    List<NgrokQuotaMetric> metrics = viewModel.metrics(NOW);
    assertEquals(4, metrics.size());
    assertEquals(new NgrokQuotaMetric("Requests", "283 / 20,000", "1.42%", 142), metrics.get(0));
    assertEquals(new NgrokQuotaMetric("Bytes", "15.77 MiB / 1 GiB", "1.54%", 154), metrics.get(1));
    assertEquals(new NgrokQuotaMetric("TCP", "0 / 5,000", "0.00%", 0), metrics.get(2));
    assertEquals(
        new NgrokQuotaMetric("Period", "resets on the 1st (UTC)", "57.55%", 5_755), metrics.get(3));
  }

  private static void rendersCachedAccountUsageWithTimestamp() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.CACHED_SCOPED_PAT));

    assertContains(
        "Source: cached ngrok account (scoped PAT) \u00b7 fetched 2026-12-18 19:42 UTC",
        viewModel.sourceLine());
    assertEquals("Requests 283 / 20,000 \u00b7 1.42%", viewModel.metrics(NOW).get(0).text());
  }

  private static void rendersAccountExhaustionAndMetersAgainstAccountLimits() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    NgrokAccountUsage partial =
        new NgrokAccountUsage(500L, 100_000L, 5L, 1_000_000_000L, 250L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(partial, FETCHED_AT, NgrokQuotaMeter.Source.SCOPED_PAT));
    assertEquals("Requests 500 / 100,000 \u00b7 0.50%", viewModel.metrics(NOW).get(0).text());
    assertEquals(50, viewModel.requestPermille());
    assertEquals(500, viewModel.tcpPermille());

    NgrokAccountUsage exhausted =
        new NgrokAccountUsage(20_000L, 20_000L, 1_073_741_824L, 1_073_741_824L, 5_000L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(exhausted, FETCHED_AT, NgrokQuotaMeter.Source.SCOPED_PAT));
    assertEquals("Status: limit reached (requests, bytes, tcp)", lastLine(viewModel.summaryText()));
    assertEquals(10_000, viewModel.requestPermille());
    assertEquals(10_000, viewModel.bytePermille());
    assertEquals(10_000, viewModel.tcpPermille());
  }

  private static void labelsLocalOfflineFallback() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(7L, 70L), NgrokQuotaMeter.Source.LOCAL_OFFLINE));
    assertContains("Source: local count (offline)", viewModel.sourceLine());
    assertContains("Requests 7 / 20,000", viewModel.metrics(NOW).get(0).text());
  }

  private static void labelsLocalSelectedFallback() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(7L, 70L), NgrokQuotaMeter.Source.LOCAL_SELECTED));
    assertContains("Source: local count (selected)", viewModel.sourceLine());
  }

  private static void rendersFetchErrorAlongsideFallbackAndCachedMeters() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(new NgrokQuotaSnapshot(7L, 70L), NgrokQuotaMeter.Source.LOCAL_OFFLINE)
            .withFetchError("scoped PAT: ngrok MCP HTTP status 401"));
    String localSummary = viewModel.summaryText();
    assertContains("Status: within quota", localSummary);
    assertContains("Fetch error: scoped PAT: ngrok MCP HTTP status 401", localSummary);
    assertEquals(4, viewModel.requestPermille());

    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.CACHED_SCOPED_PAT)
            .withFetchError("ngrok MCP HTTP status 503"));
    String accountSummary = viewModel.summaryText();
    assertContains("Status: within quota", accountSummary);
    assertContains("Fetch error: ngrok MCP HTTP status 503", accountSummary);
  }

  private static void labelsOAuthSources() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.OAUTH));
    assertContains("Source: ngrok account (OAuth)", viewModel.sourceLine());
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.CACHED_OAUTH));
    assertContains("Source: cached ngrok account (OAuth)", viewModel.sourceLine());
  }

  private static void formatsPercentLabelsResetDateAndLocalPeriod() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(1L, 418L), NgrokQuotaMeter.Source.LOCAL_OFFLINE));
    NgrokQuotaMetric localPeriod = viewModel.metrics(NOW).get(3);
    assertEquals(
        "counted locally since 2026-12-01 \u00b7 resets on the 1st (UTC)", localPeriod.value());
    assertEquals("57.55%", localPeriod.percent());
    assertEquals("Requests 1 / 20,000 \u00b7 <0.01%", viewModel.metrics(NOW).get(0).text());
    assertEquals("Bytes 418 B / 1 GB \u00b7 <0.01%", viewModel.metrics(NOW).get(1).text());
    assertEquals("<0.01%", viewModel.requestPercentText());
    assertEquals("<0.01%", viewModel.bytePercentText());

    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.SCOPED_PAT));
    assertEquals("1.42%", viewModel.requestPercentText());
    assertEquals("1.54%", viewModel.bytePercentText());
    assertEquals("0.00%", viewModel.tcpPercentText());
    assertEquals("resets on the 1st (UTC)", viewModel.periodText(NOW));
    assertNotContains(viewModel.periodText(NOW), "counted locally since");
  }

  private static void periodRowTracksElapsedBillingMonth() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    long monthStart = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();

    NgrokQuotaMetric atStart = viewModel.metrics(monthStart).get(3);

    assertEquals("Period", atStart.label());
    assertEquals("0.00%", atStart.percent());
    assertEquals(0, atStart.permille());
    assertEquals("57.55%", viewModel.periodPercentText(NOW));
    assertEquals(5_755, viewModel.periodPermille(NOW));
  }

  private static void rejectsNullMeterAndInvalidMetric() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    try {
      viewModel.replace(null);
    } catch (NullPointerException expected) {
      assertRejectsMetric("", "0", "0.00%", 0);
      assertRejectsMetric("Requests", " ", "0.00%", 0);
      assertRejectsMetric("Requests", "0", null, 0);
      assertRejectsMetric("Requests", "0", "0.00%", -1);
      assertRejectsMetric("Requests", "0", "0.00%", 10_001);
      assertThrows(IllegalArgumentException.class, () -> viewModel.metrics(-1L));
      return;
    }
    throw new AssertionError("expected NullPointerException");
  }

  private static void assertRejectsMetric(
      String label, String value, String percent, int permille) {
    try {
      new NgrokQuotaMetric(label, value, percent, permille);
    } catch (IllegalArgumentException | NullPointerException expected) {
      return;
    }
    throw new AssertionError("expected invalid metric rejection for " + label);
  }

  private static void assertThrows(Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static String lastLine(String text) {
    int breakIndex = text.lastIndexOf('\n');
    return breakIndex < 0 ? text : text.substring(breakIndex + 1);
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
