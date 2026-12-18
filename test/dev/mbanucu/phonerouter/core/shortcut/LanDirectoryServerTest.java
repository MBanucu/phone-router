package dev.mbanucu.phonerouter.core.shortcut;

import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.HttpResult;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.RecordingLog;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertConnectRefused;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertEquals;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertFalse;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertThrows;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertTrue;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.freePort;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.httpGet;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.privateBindableAddress;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.snapshot;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JVM tests for the LAN directory HTTP listeners reconciled from local interfaces. */
public final class LanDirectoryServerTest {
  public static void main(String[] args) throws Exception {
    String host = privateBindableAddress();
    servesDirectoryOnHotspotAddressAndStopsWhenHotspotTurnsOff(host);
    refusesPublicAddressesAndSkipsCellularInterfaces(host);
    enumerationFailureClosesListeners(host);
    bindFailureFailsClosedAndRetriesOnNextTick(host);
    closeStopsAllListenersAndIgnoresLaterTicks(host);
    validatesConfiguration(host);
    System.out.println("PASS LanDirectoryServerTest");
  }

  private static void servesDirectoryOnHotspotAddressAndStopsWhenHotspotTurnsOff(String host)
      throws Exception {
    int port = freePort(host);
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    snapshots.add(snapshot("swlan0", true, host));
    RecordingLog log = new RecordingLog();
    try (LanDirectoryServer directory = directory(snapshots, port, log)) {
      directory.tick();

      HttpResult on = httpGet(host, port, "/_health", Map.of());
      assertEquals(200, on.status());
      assertEquals("lan directory ok", on.body());
      assertEquals(1, directory.bindingCount());
      assertTrue(
          log.infoContains("lan directory started on " + host + ":" + port),
          "expected started transition log");

      snapshots.clear();
      directory.tick();

      assertEquals(0, directory.bindingCount());
      assertConnectRefused(host, port);
      assertTrue(
          log.infoContains("lan directory stopped on " + host + ":" + port),
          "expected stopped transition log");

      snapshots.add(snapshot("swlan0", true, host));
      directory.tick();
      assertEquals(200, httpGet(host, port, "/_health", Map.of()).status());
    }
  }

  private static void refusesPublicAddressesAndSkipsCellularInterfaces(String host)
      throws Exception {
    int port = freePort(host);
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    snapshots.add(snapshot("swlan0", true, host));
    snapshots.add(snapshot("wlan0", true, "203.0.113.10"));
    snapshots.add(snapshot("ccmni3", true, "10.0.0.5"));
    RecordingLog log = new RecordingLog();
    try (LanDirectoryServer directory = directory(snapshots, port, log)) {
      directory.tick();

      assertEquals(1, directory.bindingCount());
      assertTrue(
          log.warnContains("lan directory refused bind address 203.0.113.10 on wlan0"),
          "expected public address refusal log");
      assertFalse(log.warnContains("10.0.0.5"), "cellular interface must be skipped by kind");
      assertFalse(log.infoContains("203.0.113.10"), "public address must never bind");
      assertEquals(200, httpGet(host, port, "/_health", Map.of()).status());
    }
  }

  private static void enumerationFailureClosesListeners(String host) throws Exception {
    int port = freePort(host);
    boolean[] failing = {false};
    InterfaceEnumerator enumerator =
        new InterfaceEnumerator(() -> {
          if (failing[0]) {
            throw new IOException("boom");
          }
          return List.of(snapshot("swlan0", true, host));
        });
    RecordingLog log = new RecordingLog();
    try (LanDirectoryServer directory = new LanDirectoryServer(enumerator, config(port, log))) {
      directory.tick();
      assertEquals(200, httpGet(host, port, "/_health", Map.of()).status());

      failing[0] = true;
      directory.tick();

      assertEquals(0, directory.bindingCount());
      assertConnectRefused(host, port);
      assertTrue(
          log.warnContains("lan directory interface enumeration failed: boom"),
          "expected enumeration failure warning");
    }
  }

  private static void bindFailureFailsClosedAndRetriesOnNextTick(String host) throws Exception {
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    snapshots.add(snapshot("swlan0", true, host));
    RecordingLog log = new RecordingLog();
    try (ServerSocket occupant = new ServerSocket(0, 1, InetAddress.getByName(host))) {
      int port = occupant.getLocalPort();
      try (LanDirectoryServer directory = directory(snapshots, port, log)) {
        directory.tick();
        directory.tick();

        assertEquals(0, directory.bindingCount());
        long warnings =
            log.warns.stream()
                .filter(line -> line.contains("lan directory bind failed on " + host + ":" + port))
                .count();
        assertEquals(1L, warnings);

        occupant.close();
        directory.tick();

        assertEquals(1, directory.bindingCount());
        assertEquals(200, httpGet(host, port, "/_health", Map.of()).status());
      }
    }
  }

  private static void closeStopsAllListenersAndIgnoresLaterTicks(String host) throws Exception {
    int port = freePort(host);
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    snapshots.add(snapshot("swlan0", true, host));
    RecordingLog log = new RecordingLog();
    LanDirectoryServer directory = directory(snapshots, port, log);
    directory.tick();
    assertEquals(200, httpGet(host, port, "/_health", Map.of()).status());

    directory.close();

    assertEquals(0, directory.bindingCount());
    assertConnectRefused(host, port);
    directory.tick();
    assertEquals(0, directory.bindingCount());
    directory.close();
    assertEquals(0, directory.bindingCount());
  }

  private static void validatesConfiguration(String host) throws Exception {
    int port = freePort(host);
    HttpServer.Handler handler =
        request -> Response.text(200, "text/plain; charset=utf-8", "lan directory ok");
    RecordingLog log = new RecordingLog();
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.of());

    assertThrows(
        IllegalArgumentException.class,
        () -> new LanDirectoryServer(null, new LanDirectoryConfig(port, handler, log)));
    assertThrows(IllegalArgumentException.class, () -> new LanDirectoryServer(enumerator, null));
    assertThrows(IllegalArgumentException.class, () -> new LanDirectoryConfig(0, handler, log));
    assertThrows(IllegalArgumentException.class, () -> new LanDirectoryConfig(65536, handler, log));
    assertThrows(IllegalArgumentException.class, () -> new LanDirectoryConfig(port, null, log));
    assertThrows(IllegalArgumentException.class, () -> new LanDirectoryConfig(port, handler, null));
  }

  private static LanDirectoryServer directory(
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots, int port, RecordingLog log) {
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    return new LanDirectoryServer(enumerator, config(port, log));
  }

  private static LanDirectoryConfig config(int port, RecordingLog log) {
    HttpServer.Handler handler =
        request -> Response.text(200, "text/plain; charset=utf-8", "lan directory ok");
    return new LanDirectoryConfig(port, handler, log);
  }
}
