package dev.mbanucu.phonerouter.core.shortcut;

import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.EchoServer;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.RecordingLog;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertConnectRefused;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertEcho;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertEquals;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertFalse;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertThrows;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertTrue;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.connect;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.privateBindableAddress;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.snapshot;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/** JVM tests for the LAN shortcut TCP forwarder lifecycle, guards and byte relay. */
public final class LanForwarderTest {
  public static void main(String[] args) throws Exception {
    String host = privateBindableAddress();
    forwardsBytesFromHotspotAddressToLoopbackUpstream(host);
    unbindsForwarderWhenHotspotTurnsOff(host);
    refusesPublicAddressesAndCellularInterfaces(host);
    refusesNonLoopbackUpstreams(host);
    bindFailureFailsClosedAndRetriesOnNextTick(host);
    closesIdleConnectionsAfterTimeout(host);
    closesAllBindingsAndConnectionsOnClose(host);
    enumerationFailureStopsAllBindings(host);
    validatesConstructorInputs(host);
    System.out.println("PASS LanForwarderTest");
  }

  private static void forwardsBytesFromHotspotAddressToLoopbackUpstream(String host)
      throws Exception {
    try (EchoServer echo = new EchoServer()) {
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      RecordingLog log = new RecordingLog();
      try (LanForwarder forwarder = forwarder(snapshots, List.of(target(echo.port())), log)) {
        forwarder.tick();

        assertEcho(host, echo.port(), "ping");
        assertEquals(1, forwarder.bindingCount());
        assertTrue(
            log.infoContains("lan forwarder started herdr " + host + ":" + echo.port()),
            "expected started transition log");
      }
    }
  }

  private static void unbindsForwarderWhenHotspotTurnsOff(String host) throws Exception {
    try (EchoServer echo = new EchoServer()) {
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      RecordingLog log = new RecordingLog();
      try (LanForwarder forwarder = forwarder(snapshots, List.of(target(echo.port())), log)) {
        forwarder.tick();
        assertEcho(host, echo.port(), "on");

        snapshots.clear();
        forwarder.tick();

        assertEquals(0, forwarder.bindingCount());
        assertConnectRefused(host, echo.port());
        assertTrue(
            log.infoContains("lan forwarder stopped herdr " + host + ":" + echo.port()),
            "expected stopped transition log");
      }
    }
  }

  private static void refusesPublicAddressesAndCellularInterfaces(String host) throws Exception {
    assertFalse(BindAddressPolicy.allows("0.0.0.0"), "wildcard IPv4 must be refused");
    assertFalse(BindAddressPolicy.allows("::"), "wildcard IPv6 must be refused");
    assertFalse(BindAddressPolicy.allows("127.0.0.1"), "loopback must be refused");
    assertFalse(BindAddressPolicy.allows("8.8.8.8"), "public IPv4 must be refused");
    assertFalse(BindAddressPolicy.allows("fe80::1"), "link-local IPv6 must be refused");
    assertFalse(BindAddressPolicy.allows("not-an-address"), "hostnames must be refused");
    assertTrue(BindAddressPolicy.allows(host), "private address must be allowed");

    try (EchoServer echo = new EchoServer()) {
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("wlan0", true, "8.8.8.8"));
      snapshots.add(snapshot("rmnet0", true, host));
      snapshots.add(snapshot("ccmni3", true, host));
      RecordingLog log = new RecordingLog();
      try (LanForwarder forwarder = forwarder(snapshots, List.of(target(echo.port())), log)) {
        forwarder.tick();

        assertEquals(0, forwarder.bindingCount());
        assertTrue(
            log.warnContains("lan forwarder refused bind address 8.8.8.8 on wlan0"),
            "expected public address refusal log");
      }
    }
  }

  private static void refusesNonLoopbackUpstreams(String host) {
    assertEquals(Optional.empty(), LoopbackUpstream.parse("http://10.0.0.5:9000"));
    assertEquals(Optional.empty(), LoopbackUpstream.parse("https://8.8.8.8:443"));
    assertEquals(Optional.empty(), LoopbackUpstream.parse("http://evil.example:80"));
    assertEquals(Optional.empty(), LoopbackUpstream.parse("http://127.0.0.1"));
    assertEquals(Optional.empty(), LoopbackUpstream.parse("http://127.0.0.1:0"));
    assertEquals(
        Optional.of(new LoopbackUpstream("127.0.0.1", 7681)),
        LoopbackUpstream.parse("http://127.0.0.1:7681"));
    assertEquals(
        Optional.of(new LoopbackUpstream("::1", 8080)),
        LoopbackUpstream.parse("http://[::1]:8080/"));
    assertEquals(
        Optional.of(new LoopbackUpstream("localhost", 9000)),
        LoopbackUpstream.parse("LOCALHOST:9000/site"));
    assertThrows(IllegalArgumentException.class, () -> new LoopbackUpstream("10.0.0.5", 9000));
    assertEquals("127.0.0.1", LoopbackUpstream.localhost(4100).host());
    assertEquals(4100, LoopbackUpstream.localhost(4100).port());
  }

  private static void bindFailureFailsClosedAndRetriesOnNextTick(String host) throws Exception {
    try (EchoServer echo = new EchoServer()) {
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      RecordingLog log = new RecordingLog();
      try (ServerSocket blocker = new ServerSocket()) {
        blocker.bind(new InetSocketAddress(InetAddress.getByName(host), echo.port()));
        try (LanForwarder forwarder = forwarder(snapshots, List.of(target(echo.port())), log)) {
          forwarder.tick();

          assertEquals(0, forwarder.bindingCount());
          assertTrue(
              log.warnContains(
                  "lan forwarder bind failed " + host + ":" + echo.port() + " for herdr"),
              "expected bind failure log");

          blocker.close();
          forwarder.tick();

          assertEquals(1, forwarder.bindingCount());
          assertEcho(host, echo.port(), "retry");
        }
      }
    }
  }

  private static void closesIdleConnectionsAfterTimeout(String host) throws Exception {
    try (EchoServer echo = new EchoServer()) {
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      RecordingLog log = new RecordingLog();
      ForwarderConfig config = new ForwarderConfig(4, Duration.ofMillis(150), log);
      try (LanForwarder forwarder = forwarder(snapshots, List.of(target(echo.port())), config)) {
        forwarder.tick();

        try (Socket client = connect(host, echo.port())) {
          client.setSoTimeout(3000);
          int read = client.getInputStream().read();
          assertEquals(-1, read);
        }
      }
    }
  }

  private static void closesAllBindingsAndConnectionsOnClose(String host) throws Exception {
    try (EchoServer echo = new EchoServer()) {
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      RecordingLog log = new RecordingLog();
      LanForwarder forwarder = forwarder(snapshots, List.of(target(echo.port())), log);
      forwarder.tick();
      assertEcho(host, echo.port(), "before close");
      try (Socket client = connect(host, echo.port())) {
        forwarder.close();
        forwarder.close();
        client.setSoTimeout(3000);

        assertEquals(-1, client.getInputStream().read());
        assertEquals(0, forwarder.bindingCount());
        assertConnectRefused(host, echo.port());

        forwarder.tick();
        assertEquals(0, forwarder.bindingCount());
      }
    }
  }

  private static void enumerationFailureStopsAllBindings(String host) throws Exception {
    try (EchoServer echo = new EchoServer()) {
      AtomicBoolean failing = new AtomicBoolean(false);
      InterfaceEnumerator enumerator =
          new InterfaceEnumerator(() -> {
            if (failing.get()) {
              throw new IOException("interface catalog unavailable");
            }
            return List.of(snapshot("swlan0", true, host));
          });
      RecordingLog log = new RecordingLog();
      try (LanForwarder forwarder =
          new LanForwarder(
              enumerator,
              () -> List.of(target(echo.port())),
              new ForwarderConfig(4, Duration.ofSeconds(2), log))) {
        forwarder.tick();
        assertEcho(host, echo.port(), "up");

        failing.set(true);
        forwarder.tick();

        assertEquals(0, forwarder.bindingCount());
        assertConnectRefused(host, echo.port());
        assertTrue(
            log.warnContains("lan forwarder interface enumeration failed"),
            "expected enumeration failure log");
      }
    }
  }

  private static void validatesConstructorInputs(String host) {
    RecordingLog log = new RecordingLog();
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.of());
    ForwardTargetSource targets = () -> List.of();
    ForwarderConfig config = ForwarderConfig.defaults(log);

    assertThrows(
        IllegalArgumentException.class, () -> new ForwarderConfig(0, Duration.ofSeconds(1), log));
    assertThrows(IllegalArgumentException.class, () -> new ForwarderConfig(1, Duration.ZERO, log));
    assertThrows(
        IllegalArgumentException.class, () -> new ForwarderConfig(1, Duration.ofSeconds(-1), log));
    assertThrows(IllegalArgumentException.class, () -> new ForwarderConfig(1, null, log));
    assertThrows(
        IllegalArgumentException.class, () -> new ForwarderConfig(1, Duration.ofSeconds(1), null));
    assertThrows(IllegalArgumentException.class, () -> new LanForwarder(null, targets, config));
    assertThrows(IllegalArgumentException.class, () -> new LanForwarder(enumerator, null, config));
    assertThrows(IllegalArgumentException.class, () -> new LanForwarder(enumerator, targets, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ForwardTarget("", LoopbackUpstream.localhost(80)));
    assertThrows(IllegalArgumentException.class, () -> new ForwardTarget("herdr", null));
    assertThrows(IllegalArgumentException.class, () -> LoopbackUpstream.localhost(0));
    assertEquals(16, ForwarderConfig.DEFAULT_MAX_CONNECTIONS);
    assertEquals(Duration.ofSeconds(60), ForwarderConfig.DEFAULT_IDLE_TIMEOUT);
    assertEquals(150L, new ForwarderConfig(4, Duration.ofMillis(150), log).idleTimeoutMillis());
  }

  private static ForwardTarget target(int port) {
    return new ForwardTarget("herdr", LoopbackUpstream.localhost(port));
  }

  private static LanForwarder forwarder(
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots,
      List<ForwardTarget> targets,
      RecordingLog log) {
    return forwarder(snapshots, targets, new ForwarderConfig(4, Duration.ofSeconds(2), log));
  }

  private static LanForwarder forwarder(
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots,
      List<ForwardTarget> targets,
      ForwarderConfig config) {
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    return new LanForwarder(enumerator, () -> List.copyOf(targets), config);
  }
}
