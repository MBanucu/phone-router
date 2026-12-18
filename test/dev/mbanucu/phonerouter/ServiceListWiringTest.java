package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Wiring test: RouterService publishes the catalog snapshot and Routes renders it live. */
public final class ServiceListWiringTest {
  public static void main(String[] args) throws IOException {
    routerServicePublishesCatalogOnTickAndClearsOnStop();
    mainActivityRefreshesRoutesFromSharedSnapshotWithoutTokens();
    System.out.println("PASS ServiceListWiringTest");
  }

  private static void routerServicePublishesCatalogOnTickAndClearsOnStop() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertContains(source, "new ServiceCatalog(");
    assertContains(source, "STORE.updateServices(catalog.snapshot());");
    assertContains(source, "refreshServiceList();");
    assertContains(source, "public static AppStateSnapshot appState()");
    assertContains(source, "STORE.updateServices(ServiceListSnapshot.empty());");
    String rotationLoop = source.substring(source.indexOf("private void startRotationLoop()"));
    assertContains(rotationLoop, "refreshServiceList();");
  }

  private static void mainActivityRefreshesRoutesFromSharedSnapshotWithoutTokens()
      throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));

    assertContains(source, "RoutesPanel");
    assertContains(source, "routesPanel.refresh(snapshot, now)");
    assertContains(source, "REFRESH_INTERVAL_MS = 1000L");
    assertContains(source, "postDelayed(refreshTask");
    String panelSource =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RoutesPanel.java"));
    assertNotContains(panelSource.toLowerCase(Locale.ROOT), "token");
    String viewModelSource =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/core/ui/RoutesViewModel.java"));
    assertNotContains(viewModelSource.toLowerCase(Locale.ROOT), "token");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }
}
