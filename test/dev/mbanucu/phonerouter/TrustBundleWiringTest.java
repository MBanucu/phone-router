package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: production directory serves the signed trust bundle from app-private storage. */
public final class TrustBundleWiringTest {
  public static void main(String[] args) throws IOException {
    productionServiceWiresTrustBundleFromAppPrivateStorage();
    System.out.println("PASS TrustBundleWiringTest");
  }

  private static void productionServiceWiresTrustBundleFromAppPrivateStorage() throws IOException {
    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));
    assertContains(service, "new TrustBundleEndpoint(");
    assertContains(service, "TrustBundleEndpoint.APP_PRIVATE_RELATIVE_PATH");
    assertContains(service, "getFilesDir()");
    assertContains(service, "trustBundle");
    assertContains(service, "new RouterHandler(");

    String handler =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/core/RouterHandler.java"));
    assertContains(handler, "TrustBundleEndpoint.PATH");
    assertContains(handler, "trustBundle.handle(request)");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }
}
