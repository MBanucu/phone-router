package dev.mbanucu.phonerouter.core.shortcut;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** JVM tests for local network interface classification, filtering and log formatting. */
public final class InterfaceEnumeratorTest {

  public static void main(String[] args) throws Exception {
    classifiesInterfaceNames();
    enumeratesUpClassifiedInterfacesWithUsableAddresses();
    skipsUnclassifiedInactiveAndAddresslessInterfaces();
    describesInterfacesForLogs();
    describesEmptyInventoryAsNone();
    validatesLocalInterfaceEntries();
    System.out.println("PASS InterfaceEnumeratorTest");
  }

  private static void classifiesInterfaceNames() {
    assertEquals(Optional.of(InterfaceKind.HOTSPOT), InterfaceKind.fromName("ap0"));
    assertEquals(Optional.of(InterfaceKind.HOTSPOT), InterfaceKind.fromName("ap_br_ap0"));
    assertEquals(Optional.of(InterfaceKind.HOTSPOT), InterfaceKind.fromName("swlan0"));
    assertEquals(Optional.of(InterfaceKind.HOTSPOT), InterfaceKind.fromName("softap1"));
    assertEquals(Optional.of(InterfaceKind.WIFI), InterfaceKind.fromName("wlan0"));
    assertEquals(Optional.of(InterfaceKind.WIFI), InterfaceKind.fromName("wlan1"));
    assertEquals(Optional.of(InterfaceKind.USB), InterfaceKind.fromName("rndis0"));
    assertEquals(Optional.of(InterfaceKind.USB), InterfaceKind.fromName("usb0"));

    assertEquals(Optional.empty(), InterfaceKind.fromName("lo"));
    assertEquals(Optional.empty(), InterfaceKind.fromName("ccmni3"));
    assertEquals(Optional.empty(), InterfaceKind.fromName("p2p0"));
    assertEquals(Optional.empty(), InterfaceKind.fromName("apx"));
    assertEquals(Optional.empty(), InterfaceKind.fromName("wlan"));
    assertEquals(Optional.empty(), InterfaceKind.fromName(""));
    assertEquals(Optional.empty(), InterfaceKind.fromName(null));
    assertEquals("hotspot", InterfaceKind.HOTSPOT.wireValue());
    assertEquals("wifi", InterfaceKind.WIFI.wireValue());
    assertEquals("usb", InterfaceKind.USB.wireValue());
  }

  private static void enumeratesUpClassifiedInterfacesWithUsableAddresses() throws Exception {
    InterfaceEnumerator enumerator =
        new InterfaceEnumerator(() ->
            List.of(
                snapshot("wlan0", true, "192.168.1.20", "fe80::2", "2001:db8::1"),
                snapshot("ap0", true, "10.163.139.67", "2a02:db8::77", "fe80::1"),
                snapshot("rndis0", true, "192.168.42.129"),
                snapshot("ap1", true, "127.0.0.1", "fe80::9", "::1")));

    assertEquals(
        List.of(
            new LocalInterface(
                InterfaceKind.HOTSPOT,
                "ap0",
                List.of("10.163.139.67", hostAddress("2a02:db8::77"))),
            new LocalInterface(
                InterfaceKind.WIFI, "wlan0", List.of("192.168.1.20", hostAddress("2001:db8::1"))),
            new LocalInterface(InterfaceKind.USB, "rndis0", List.of("192.168.42.129"))),
        enumerator.enumerate());
  }

  private static void skipsUnclassifiedInactiveAndAddresslessInterfaces() throws Exception {
    InterfaceEnumerator enumerator =
        new InterfaceEnumerator(() ->
            List.of(
                snapshot("ccmni3", true, "10.200.212.174"),
                snapshot("wlan1", false, "192.168.1.21"),
                snapshot("usb0", true),
                snapshot("lo", true, "127.0.0.1", "::1"),
                snapshot("eth0", true, "172.16.0.1")));

    assertEquals(List.of(), enumerator.enumerate());
  }

  private static void describesInterfacesForLogs() throws Exception {
    InterfaceEnumerator enumerator =
        new InterfaceEnumerator(() ->
            List.of(
                snapshot("wlan0", true, "192.168.1.20"),
                snapshot("rndis0", true, "192.168.42.129"),
                snapshot("ap0", true, "10.163.139.67")));

    assertEquals(
        "local interfaces: hotspot ap0 [10.163.139.67]; "
            + "wifi wlan0 [192.168.1.20]; "
            + "usb rndis0 [192.168.42.129]",
        enumerator.describe());
  }

  private static void describesEmptyInventoryAsNone() throws Exception {
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.of());

    assertEquals(List.of(), enumerator.enumerate());
    assertEquals("local interfaces: none", enumerator.describe());
  }

  private static void validatesLocalInterfaceEntries() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new LocalInterface(InterfaceKind.WIFI, " ", List.of("192.168.1.20")));
    assertThrows(
        IllegalArgumentException.class,
        () -> new LocalInterface(InterfaceKind.WIFI, "wlan0", List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new LocalInterface(null, "wlan0", List.of("192.168.1.20")));
  }

  private static InterfaceEnumerator.InterfaceSnapshot snapshot(
      String name, boolean up, String... addresses) throws IOException {
    List<InetAddress> parsed = new ArrayList<>();
    for (String address : addresses) {
      parsed.add(InetAddress.getByName(address));
    }
    return new InterfaceEnumerator.InterfaceSnapshot(name, up, parsed);
  }

  private static String hostAddress(String address) throws IOException {
    return InetAddress.getByName(address).getHostAddress();
  }

  private static void assertThrows(Class<? extends Throwable> expected, Runnable action) {
    try {
      action.run();
    } catch (Throwable actual) {
      if (expected.isInstance(actual)) {
        return;
      }
      throw new AssertionError(
          "expected " + expected.getSimpleName() + " but got " + actual, actual);
    }
    throw new AssertionError("expected " + expected.getSimpleName());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
