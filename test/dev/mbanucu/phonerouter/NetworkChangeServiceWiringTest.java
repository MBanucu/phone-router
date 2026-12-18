package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: RouterService owns and ticks the network-change reconnect loop. */
public final class NetworkChangeServiceWiringTest {
  public static void main(String[] args) throws IOException {
    routerServiceWiresNetworkReconnectIntoTheServiceTick();
    System.out.println("PASS NetworkChangeServiceWiringTest");
  }

  private static void routerServiceWiresNetworkReconnectIntoTheServiceTick() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertContains(source, "import dev.mbanucu.phonerouter.core.tunnel.NetworkChangeReconnect;");
    assertContains(source, "private NetworkChangeReconnect networkReconnect;");
    assertContains(source, "networkReconnect = routing.networkReconnect(interfaceEnumerator);");
    assertContains(source, "NetworkChangeReconnect reconnect = networkReconnect;");
    assertContains(source, "reconnect.tick(now);");
    assertContains(source, "network reconnect tick failed");
    assertContains(source, "closeNetworkReconnect();");
    assertContains(source, "networkReconnect = null;");
    assertContains(source, "reconnect.close();");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }
}
