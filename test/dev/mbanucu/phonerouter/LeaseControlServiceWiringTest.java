package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring checks for directory lease shutdown through RouterService. */
public final class LeaseControlServiceWiringTest {
  public static void main(String[] args) throws IOException {
    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));
    assertContains("routerHandler.agents().shutdown();", service);
    String handler =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/core/RouterHandler.java"));
    assertContains("leaseController()", handler);
    assertContains("handoverRetired(", handler);
    System.out.println("PASS LeaseControlServiceWiringTest");
  }

  private static void assertContains(String expected, String actual) {
    if (!actual.contains(expected)) {
      throw new AssertionError("expected source to contain: " + expected);
    }
  }
}
