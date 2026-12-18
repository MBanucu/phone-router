package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Wiring test: RouterService publishes the service list snapshot and MainActivity polls it. */
public final class ServiceListWiringTest {
  public static void main(String[] args) throws IOException {
    routerServicePublishesCatalogOnTickAndClearsOnStop();
    mainActivityPollsRouterServiceSnapshotWithoutTokens();
    System.out.println("PASS ServiceListWiringTest");
  }

  private static void routerServicePublishesCatalogOnTickAndClearsOnStop() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertContains(source, "new ServiceCatalog(");
    assertContains(source, "publishedServiceList = catalog.snapshot();");
    assertContains(source, "refreshServiceList();");
    assertContains(source, "public static ServiceListSnapshot serviceListSnapshot()");
    assertContains(source, "publishedServiceList = ServiceListSnapshot.empty();");
    String rotationLoop = source.substring(source.indexOf("private void startRotationLoop()"));
    assertContains(rotationLoop, "refreshServiceList();");
  }

  private static void mainActivityPollsRouterServiceSnapshotWithoutTokens() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));

    assertContains(source, "ServiceListViewModel");
    assertContains(source, "RouterService.serviceListSnapshot()");
    assertContains(source, "servicesView.setText(");
    assertContains(source, "REFRESH_INTERVAL_MS = 1000L");
    assertContains(source, "postDelayed(refreshTask");
    assertNotContains(source.toLowerCase(Locale.ROOT), "token");
    String viewModelSource =
        Files.readString(
            Path.of("app/src/dev/mbanucu/phonerouter/core/ui/ServiceListViewModel.java"));
    assertNotContains(viewModelSource.toLowerCase(Locale.ROOT), "token");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected source not to contain <" + forbidden + ">");
    }
  }
}
