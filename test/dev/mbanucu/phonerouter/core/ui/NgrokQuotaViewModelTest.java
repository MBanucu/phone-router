package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;

/** JVM tests for the Android-free Status ngrok quota meter. */
public final class NgrokQuotaViewModelTest {
  public static void main(String[] args) {
    rendersZeroUsageWithinQuotaAndEmptyMeters();
    rendersPartialUsageAndMeterFractions();
    showsLimitReachedAndClampsMeters();
    formatsByteUnits();
    rejectsNullSnapshot();
    System.out.println("PASS NgrokQuotaViewModelTest");
  }

  private static void rendersZeroUsageWithinQuotaAndEmptyMeters() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();

    assertEquals(
        String.join("\n", "Requests: 0 / 20,000", "Bytes: 0 B / 1 GB", "Status: within quota"),
        viewModel.view());
    assertEquals(0, viewModel.requestPermille());
    assertEquals(0, viewModel.bytePermille());
  }

  private static void rendersPartialUsageAndMeterFractions() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(new NgrokQuotaSnapshot(1_000L, 500_000_000L));

    assertEquals(
        String.join(
            "\n", "Requests: 1,000 / 20,000", "Bytes: 500.0 MB / 1 GB", "Status: within quota"),
        viewModel.view());
    assertEquals(500, viewModel.requestPermille());
    assertEquals(5_000, viewModel.bytePermille());
  }

  private static void showsLimitReachedAndClampsMeters() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(new NgrokQuotaSnapshot(20_000L, 0L));
    assertEquals("Status: limit reached (requests)", lastLine(viewModel.view()));
    assertEquals(10_000, viewModel.requestPermille());

    viewModel.replace(new NgrokQuotaSnapshot(0L, 1_000_000_000L));
    assertEquals("Status: limit reached (bytes)", lastLine(viewModel.view()));
    assertEquals(10_000, viewModel.bytePermille());

    viewModel.replace(new NgrokQuotaSnapshot(30_000L, 2_000_000_000L));
    assertEquals("Status: limit reached (requests, bytes)", lastLine(viewModel.view()));
    assertEquals(10_000, viewModel.requestPermille());
    assertEquals(10_000, viewModel.bytePermille());
  }

  private static void formatsByteUnits() {
    NgrokQuotaViewModel viewModel = new NgrokQuotaViewModel();
    viewModel.replace(new NgrokQuotaSnapshot(0L, 999L));
    assertContains("Bytes: 999 B / 1 GB", viewModel.view());
    viewModel.replace(new NgrokQuotaSnapshot(0L, 1_500L));
    assertContains("Bytes: 1.5 KB / 1 GB", viewModel.view());
    viewModel.replace(new NgrokQuotaSnapshot(0L, 2_500_000_000L));
    assertContains("Bytes: 2.5 GB / 1 GB", viewModel.view());
  }

  private static void rejectsNullSnapshot() {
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
