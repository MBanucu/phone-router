package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import java.time.Instant;

/** JVM tests for the Android-free Status ngrok quota meter. */
public final class NgrokQuotaViewModelTest {
  private static final long FETCHED_AT = Instant.parse("2026-12-18T19:42:00Z").toEpochMilli();

  public static void main(String[] args) {
    rendersZeroLocalUsageWithinQuotaAndEmptyMeters();
    rendersLocalPartialUsageAndMeterFractions();
    showsLocalLimitReachedAndClampsMeters();
    formatsLocalByteUnits();
    rendersAccountUsageLimitsTcpAndFetchedTimestamp();
    rendersCachedAccountUsageWithTimestamp();
    rendersAccountExhaustionAndMetersAgainstAccountLimits();
    labelsLocalOfflineFallback();
    labelsLocalSelectedFallback();
    rendersFetchErrorAlongsideFallbackAndCachedMeters();
    labelsOAuthSources();
    rejectsNullMeter();
    System.out.println("PASS NgrokQuotaViewModelTest");
  }

  private static void rendersZeroLocalUsageWithinQuotaAndEmptyMeters() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();

    assertEquals(
        String.join(
            "\n",
            "Source: local count (no token)",
            "Requests: 0 / 20,000",
            "Bytes: 0 B / 1 GB",
            "Status: within quota"),
        viewModel.view());
    assertEquals(0, viewModel.requestPermille());
    assertEquals(0, viewModel.bytePermille());
    assertEquals(0, viewModel.tcpPermille());
  }

  private static void rendersLocalPartialUsageAndMeterFractions() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(1_000L, 500_000_000L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));

    assertEquals(
        String.join(
            "\n",
            "Source: local count (no token)",
            "Requests: 1,000 / 20,000",
            "Bytes: 500.0 MB / 1 GB",
            "Status: within quota"),
        viewModel.view());
    assertEquals(500, viewModel.requestPermille());
    assertEquals(5_000, viewModel.bytePermille());
    assertEquals(0, viewModel.tcpPermille());
  }

  private static void showsLocalLimitReachedAndClampsMeters() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(20_000L, 0L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Status: limit reached (requests)", lastLine(viewModel.view()));
    assertEquals(10_000, viewModel.requestPermille());

    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(0L, 1_000_000_000L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Status: limit reached (bytes)", lastLine(viewModel.view()));
    assertEquals(10_000, viewModel.bytePermille());

    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(30_000L, 2_000_000_000L),
            NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertEquals("Status: limit reached (requests, bytes)", lastLine(viewModel.view()));
    assertEquals(10_000, viewModel.requestPermille());
    assertEquals(10_000, viewModel.bytePermille());
  }

  private static void formatsLocalByteUnits() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(0L, 999L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertContains("Bytes: 999 B / 1 GB", viewModel.view());
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(0L, 1_500L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertContains("Bytes: 1.5 KB / 1 GB", viewModel.view());
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(0L, 2_500_000_000L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN));
    assertContains("Bytes: 2.5 GB / 1 GB", viewModel.view());
  }

  private static void rendersAccountUsageLimitsTcpAndFetchedTimestamp() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.SCOPED_PAT));

    assertEquals(
        String.join(
            "\n",
            "Source: ngrok account (scoped PAT) \u00b7 fetched 2026-12-18 19:42 UTC",
            "Requests: 283 / 20,000",
            "Bytes: 15.77 MiB / 1 GiB",
            "TCP: 0 / 5,000",
            "Status: within quota"),
        viewModel.view());
  }

  private static void rendersCachedAccountUsageWithTimestamp() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.CACHED_SCOPED_PAT));

    assertContains(
        "Source: cached ngrok account (scoped PAT) \u00b7 fetched 2026-12-18 19:42 UTC",
        viewModel.view());
    assertContains("Requests: 283 / 20,000", viewModel.view());
  }

  private static void rendersAccountExhaustionAndMetersAgainstAccountLimits() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    NgrokAccountUsage partial =
        new NgrokAccountUsage(500L, 100_000L, 5L, 1_000_000_000L, 250L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(partial, FETCHED_AT, NgrokQuotaMeter.Source.SCOPED_PAT));
    assertContains("Requests: 500 / 100,000", viewModel.view());
    assertEquals(50, viewModel.requestPermille());
    assertEquals(500, viewModel.tcpPermille());

    NgrokAccountUsage exhausted =
        new NgrokAccountUsage(20_000L, 20_000L, 1_073_741_824L, 1_073_741_824L, 5_000L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(exhausted, FETCHED_AT, NgrokQuotaMeter.Source.SCOPED_PAT));
    assertEquals("Status: limit reached (requests, bytes, tcp)", lastLine(viewModel.view()));
    assertEquals(10_000, viewModel.requestPermille());
    assertEquals(10_000, viewModel.bytePermille());
    assertEquals(10_000, viewModel.tcpPermille());
  }

  private static void labelsLocalOfflineFallback() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(7L, 70L), NgrokQuotaMeter.Source.LOCAL_OFFLINE));
    assertContains("Source: local count (offline)", viewModel.view());
    assertContains("Requests: 7 / 20,000", viewModel.view());
  }

  private static void labelsLocalSelectedFallback() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(7L, 70L), NgrokQuotaMeter.Source.LOCAL_SELECTED));
    assertContains("Source: local count (selected)", viewModel.view());
  }

  private static void rendersFetchErrorAlongsideFallbackAndCachedMeters() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(
        NgrokQuotaMeter.local(
                new NgrokQuotaSnapshot(7L, 70L), NgrokQuotaMeter.Source.LOCAL_OFFLINE)
            .withFetchError("scoped PAT: ngrok MCP HTTP status 401"));
    assertContains("Source: local count (offline)", viewModel.view());
    assertContains("Fetch error: scoped PAT: ngrok MCP HTTP status 401", viewModel.view());
    assertEquals(7_000, viewModel.requestPermille());

    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.CACHED_SCOPED_PAT)
            .withFetchError("ngrok MCP HTTP status 503"));
    assertContains("Source: cached ngrok account (scoped PAT)", viewModel.view());
    assertContains("Fetch error: ngrok MCP HTTP status 503", viewModel.view());
  }

  private static void labelsOAuthSources() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    viewModel.replace(NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.OAUTH));
    assertContains("Source: ngrok account (OAuth)", viewModel.view());
    viewModel.replace(
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.CACHED_OAUTH));
    assertContains("Source: cached ngrok account (OAuth)", viewModel.view());
  }

  private static void rejectsNullMeter() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    try {
      viewModel.replace(null);
    } catch (NullPointerException expected) {
      return;
    }
    throw new AssertionError("expected NullPointerException");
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

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
