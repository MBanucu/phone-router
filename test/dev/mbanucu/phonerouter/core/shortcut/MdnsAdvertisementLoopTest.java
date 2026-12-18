package dev.mbanucu.phonerouter.core.shortcut;

import static dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementTestSupport.FakeRegistrar;
import static dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementTestSupport.RecordingLog;
import static dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementTestSupport.snapshot;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JVM tests for the tick-driven mDNS advertisement lifecycle and failure handling. */
public final class MdnsAdvertisementLoopTest {
  public static void main(String[] args) throws Exception {
    togglesLanAndRegistersDirectoryAndShortcutServices();
    reRegistersOnNetworkAddressChange();
    reconcilesServiceTargetChangesWithoutChurningDirectory();
    asyncRegistrationFailureIsNotRegisteredAndRetriesOnTick();
    synchronousRegistrationFailureIsLoggedAndRetried();
    staleSuccessAfterWithdrawalIsUnregisteredAgain();
    enumerationFailureWithdrawsAndRecovers();
    closeWithdrawsEverythingAndIgnoresLaterTicks();
    ignoresPublicOnlyInterfaces();
    skipsInvalidServiceNamesAndNullTargets();
    validatesConstructorInputs();
    System.out.println("PASS MdnsAdvertisementLoopTest");
  }

  private static void togglesLanAndRegistersDirectoryAndShortcutServices() throws Exception {
    Fixture fixture = new Fixture();
    fixture.targets.add(target("herdr", 7681));

    fixture.loop.tick();
    assertEquals(List.of(), fixture.registrar.registeredInstances());
    assertEquals(List.of(), fixture.registrar.unregisteredInstances());

    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.loop.tick();

    assertEquals(
        List.of("phone-router", "phone-router-herdr"), fixture.registrar.registeredInstances());
    ServiceAdvertisement directory = fixture.registrar.registers.get(0).advertisement;
    assertEquals("_phone-router._tcp", directory.serviceType());
    assertEquals(8787, directory.port());
    assertEquals(Map.of("role", "directory"), directory.txt());
    ServiceAdvertisement shortcut = fixture.registrar.registers.get(1).advertisement;
    assertEquals(7681, shortcut.port());
    assertEquals(Map.of("role", "service", "service", "herdr"), shortcut.txt());
    assertTxtHasNoSecrets(fixture.registrar.registers);

    fixture.loop.tick();
    assertEquals(2, fixture.registrar.registers.size());
    for (FakeRegistrar.Call call : fixture.registrar.registers) {
      call.succeed();
    }
    assertTrue(fixture.log.infoContains("mdns advertised phone-router"), "expected start log");

    fixture.snapshots.clear();
    fixture.loop.tick();
    assertEquals(
        List.of("phone-router", "phone-router-herdr"), fixture.registrar.unregisteredInstances());
    assertEquals(2, fixture.registrar.registers.size());
    assertTrue(fixture.log.infoContains("mdns withdrawn phone-router-herdr"), "expected stop log");

    fixture.loop.tick();
    assertEquals(2, fixture.registrar.unregisters.size());

    fixture.snapshots.add(snapshot("wlan0", true, "192.168.1.20"));
    fixture.loop.tick();
    assertEquals(4, fixture.registrar.registers.size());
  }

  private static void reRegistersOnNetworkAddressChange() throws Exception {
    Fixture fixture = new Fixture();
    fixture.targets.add(target("herdr", 7681));
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.loop.tick();
    assertEquals(2, fixture.registrar.registers.size());

    fixture.loop.tick();
    assertEquals(2, fixture.registrar.registers.size());
    assertEquals(0, fixture.registrar.unregisters.size());

    fixture.snapshots.clear();
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.99"));
    fixture.loop.tick();
    assertEquals(
        List.of("phone-router", "phone-router-herdr"), fixture.registrar.unregisteredInstances());
    assertEquals(4, fixture.registrar.registers.size());
    assertEquals(
        List.of("phone-router", "phone-router-herdr", "phone-router", "phone-router-herdr"),
        fixture.registrar.registeredInstances());
  }

  private static void reconcilesServiceTargetChangesWithoutChurningDirectory() throws Exception {
    Fixture fixture = new Fixture();
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.targets.add(target("herdr", 7681));
    fixture.targets.add(target("notes", 9000));
    fixture.loop.tick();
    assertEquals(
        List.of("phone-router", "phone-router-herdr", "phone-router-notes"),
        fixture.registrar.registeredInstances());

    fixture.targets.removeIf(target -> target.service().equals("notes"));
    fixture.loop.tick();
    assertEquals(List.of("phone-router-notes"), fixture.registrar.unregisteredInstances());
    assertEquals(3, fixture.registrar.registers.size());

    fixture.targets.set(0, target("herdr", 7682));
    fixture.loop.tick();
    assertEquals(
        List.of("phone-router-notes", "phone-router-herdr"),
        fixture.registrar.unregisteredInstances());
    assertEquals("phone-router-herdr", fixture.registrar.registeredInstances().get(3));
    assertEquals(7682, fixture.registrar.registers.get(3).advertisement.port());
  }

  private static void asyncRegistrationFailureIsNotRegisteredAndRetriesOnTick() throws Exception {
    Fixture fixture = new Fixture();
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.loop.tick();
    assertEquals(1, fixture.registrar.registers.size());

    fixture.registrar.registers.get(0).fail("internal error");
    assertTrue(
        fixture.log.warnContains("mdns registration failed for phone-router"),
        "expected failure warning");
    assertEquals(List.of(), fixture.registrar.unregisteredInstances());

    fixture.loop.tick();
    assertEquals(2, fixture.registrar.registers.size());
    assertEquals(
        "phone-router",
        fixture.registrar.lastRegistration("phone-router").advertisement.instance());
    fixture.registrar.registers.get(1).succeed();
    assertTrue(fixture.log.infoContains("mdns advertised phone-router"), "expected success log");
  }

  private static void synchronousRegistrationFailureIsLoggedAndRetried() throws Exception {
    Fixture fixture = new Fixture();
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.registrar.registerError = new IllegalArgumentException("bad service info");
    fixture.loop.tick();
    assertEquals(List.of(), fixture.registrar.registeredInstances());
    assertTrue(
        fixture.log.warnContains("mdns registration failed for phone-router"),
        "expected synchronous failure warning");

    fixture.loop.tick();
    assertEquals(List.of("phone-router"), fixture.registrar.registeredInstances());
  }

  private static void staleSuccessAfterWithdrawalIsUnregisteredAgain() throws Exception {
    Fixture fixture = new Fixture();
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.loop.tick();
    FakeRegistrar.Call call = fixture.registrar.lastRegistration("phone-router");
    fixture.snapshots.clear();
    fixture.loop.tick();
    assertEquals(1, fixture.registrar.unregisters.size());

    call.succeed();
    assertEquals(2, fixture.registrar.unregisters.size());
    assertEquals(1, fixture.registrar.registers.size());
    fixture.loop.tick();
    assertEquals(1, fixture.registrar.registers.size());
  }

  private static void enumerationFailureWithdrawsAndRecovers() {
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    snapshots.add(snapshotUnchecked("swlan0", "192.168.43.10"));
    boolean[] failing = {false};
    InterfaceEnumerator enumerator =
        new InterfaceEnumerator(() -> {
          if (failing[0]) {
            throw new IOException("interface read failed");
          }
          return List.copyOf(snapshots);
        });
    FakeRegistrar registrar = new FakeRegistrar();
    RecordingLog log = new RecordingLog();
    MdnsAdvertisementLoop loop =
        new MdnsAdvertisementLoop(enumerator, List::of, registrar, log, 8787);
    loop.tick();
    assertEquals(1, registrar.registers.size());

    failing[0] = true;
    loop.tick();
    assertEquals(1, registrar.unregisters.size());
    assertTrue(
        log.warnContains("mdns advertisement interface enumeration failed"),
        "expected enumeration failure warning");

    loop.tick();
    assertEquals(1, registrar.unregisters.size());

    failing[0] = false;
    loop.tick();
    assertEquals(2, registrar.registers.size());
  }

  private static void closeWithdrawsEverythingAndIgnoresLaterTicks() throws Exception {
    Fixture fixture = new Fixture();
    fixture.targets.add(target("herdr", 7681));
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.loop.tick();
    assertEquals(2, fixture.registrar.registers.size());

    fixture.loop.close();
    assertEquals(
        List.of("phone-router", "phone-router-herdr"), fixture.registrar.unregisteredInstances());
    fixture.loop.close();
    fixture.loop.tick();
    assertEquals(2, fixture.registrar.unregisters.size());
    assertEquals(2, fixture.registrar.registers.size());
  }

  private static void ignoresPublicOnlyInterfaces() throws Exception {
    Fixture fixture = new Fixture();
    fixture.targets.add(target("herdr", 7681));
    fixture.snapshots.add(snapshot("wlan0", true, "203.0.113.10"));
    fixture.loop.tick();
    assertEquals(List.of(), fixture.registrar.registeredInstances());

    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.loop.tick();
    assertEquals(2, fixture.registrar.registers.size());
  }

  private static void skipsInvalidServiceNamesAndNullTargets() throws Exception {
    Fixture fixture = new Fixture();
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.targets.add(target("bad service", 7000));
    fixture.targets.add(target("a".repeat(51), 7001));
    fixture.targets.add(target("herdr", 7681));
    fixture.targets.add(null);
    fixture.loop.tick();
    assertEquals(
        List.of("phone-router", "phone-router-herdr"), fixture.registrar.registeredInstances());
    assertTrue(
        fixture.log.warnContains("mdns advertisement skipped invalid service"),
        "expected skipped service warning");
  }

  private static void validatesConstructorInputs() {
    InterfaceEnumerator enumerator = new InterfaceEnumerator(List::of);
    FakeRegistrar registrar = new FakeRegistrar();
    RecordingLog log = new RecordingLog();
    assertThrows(
        IllegalArgumentException.class,
        () -> new MdnsAdvertisementLoop(null, List::of, registrar, log, 8787));
    assertThrows(
        IllegalArgumentException.class,
        () -> new MdnsAdvertisementLoop(enumerator, null, registrar, log, 8787));
    assertThrows(
        IllegalArgumentException.class,
        () -> new MdnsAdvertisementLoop(enumerator, List::of, null, log, 8787));
    assertThrows(
        IllegalArgumentException.class,
        () -> new MdnsAdvertisementLoop(enumerator, List::of, registrar, null, 8787));
    assertThrows(
        IllegalArgumentException.class,
        () -> new MdnsAdvertisementLoop(enumerator, List::of, registrar, log, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new MdnsAdvertisementLoop(enumerator, List::of, registrar, log, 65_536));
  }

  private static void assertTxtHasNoSecrets(List<FakeRegistrar.Call> calls) {
    for (FakeRegistrar.Call call : calls) {
      for (Map.Entry<String, String> entry : call.advertisement.txt().entrySet()) {
        assertFalse(entry.getKey().contains("token"), "TXT must not contain tokens");
        assertFalse(entry.getValue().contains("token"), "TXT must not contain tokens");
        assertFalse(entry.getValue().contains("192.168."), "TXT must not expose candidates");
        assertFalse(entry.getValue().contains("127.0.0.1"), "TXT must not expose upstreams");
      }
    }
  }

  private static ForwardTarget target(String service, int port) {
    return new ForwardTarget(service, LoopbackUpstream.localhost(port));
  }

  private static InterfaceEnumerator.InterfaceSnapshot snapshotUnchecked(
      String name, String address) {
    try {
      return snapshot(name, true, address);
    } catch (IOException error) {
      throw new IllegalStateException(error);
    }
  }

  private static final class Fixture {
    final List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    final List<ForwardTarget> targets = new ArrayList<>();
    final FakeRegistrar registrar = new FakeRegistrar();
    final RecordingLog log = new RecordingLog();
    final InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    final MdnsAdvertisementLoop loop =
        new MdnsAdvertisementLoop(enumerator, () -> new ArrayList<>(targets), registrar, log, 8787);
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertFalse(boolean condition, String message) {
    if (condition) {
      throw new AssertionError(message);
    }
  }
}
