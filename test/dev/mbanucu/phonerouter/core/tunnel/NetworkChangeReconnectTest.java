package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.shortcut.InterfaceKind;
import dev.mbanucu.phonerouter.core.shortcut.LocalInterface;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for debounced, backoff-scheduled reconnect on network interface changes. */
public final class NetworkChangeReconnectTest {
  private static final long DEBOUNCE = 2_000L;

  public static void main(String[] args) {
    changeTriggersOnceAfterDebounce();
    flappingBeforeDebounceDoesNotTrigger();
    failedReconnectRetriesWithCappedBackoff();
    enumerationFailureKeepsBaselineAndDoesNotTrigger();
    closeIgnoresLaterTicks();
    validatesInputs();
    System.out.println("PASS NetworkChangeReconnectTest");
  }

  private static void changeTriggersOnceAfterDebounce() {
    Fixture fixture = new Fixture(DEBOUNCE);
    fixture.setInterfaces(List.of(wifi("192.168.1.10")));
    fixture.tick(1_000L);
    fixture.tick(1_000L);
    assertEquals(List.of(), fixture.attempts);

    fixture.setInterfaces(List.of(wifi("192.168.1.20")));
    fixture.tick(2_000L);
    fixture.tick(3_999L);
    assertEquals(List.of(), fixture.attempts);

    fixture.tick(4_000L);
    assertEquals(List.of(4_000L), fixture.attempts);
    fixture.tick(5_000L);
    fixture.tick(6_000L);
    assertEquals(List.of(4_000L), fixture.attempts);

    fixture.setInterfaces(
        List.of(
            new LocalInterface(
                InterfaceKind.HOTSPOT, "swlan0", List.of("192.168.43.10")),
            wifi("192.168.1.20")));
    fixture.tick(7_000L);
    fixture.tick(9_000L);
    assertEquals(List.of(4_000L, 9_000L), fixture.attempts);
  }

  private static void flappingBeforeDebounceDoesNotTrigger() {
    Fixture fixture = new Fixture(DEBOUNCE);
    fixture.setInterfaces(List.of(wifi("192.168.1.10")));
    fixture.tick(0L);

    fixture.setInterfaces(List.of(wifi("192.168.1.20")));
    fixture.tick(1_000L);
    fixture.setInterfaces(List.of(wifi("192.168.1.10")));
    fixture.tick(1_500L);
    fixture.tick(5_000L);
    assertEquals(List.of(), fixture.attempts);

    fixture.setInterfaces(List.of(wifi("192.168.1.20")));
    fixture.tick(6_000L);
    fixture.setInterfaces(List.of(wifi("192.168.1.30")));
    fixture.tick(7_000L);
    fixture.tick(8_500L);
    assertEquals(List.of(), fixture.attempts);
    fixture.tick(9_000L);
    assertEquals(List.of(9_000L), fixture.attempts);

    for (int index = 0; index < 4; index++) {
      String suffix = index % 2 == 0 ? "40" : "50";
      fixture.setInterfaces(List.of(wifi("192.168.1." + suffix)));
      fixture.tick(10_000L + index * 500L);
    }
    fixture.tick(20_000L);
    assertEquals(List.of(9_000L), fixture.attempts);
  }

  private static void failedReconnectRetriesWithCappedBackoff() {
    Fixture fixture = new Fixture(1_000L);
    fixture.backoff =
        new ReconnectBackoff(
            Duration.ofMillis(100), Duration.ofMillis(500), 2.0, 0.5);
    fixture.jitter = 0.0;
    fixture.maxFailures = 5;
    fixture.rebuild();
    fixture.setInterfaces(List.of(wifi("192.168.1.10")));
    fixture.tick(0L);

    fixture.setInterfaces(List.of(wifi("192.168.1.20")));
    fixture.tick(1_000L);
    assertEquals(List.of(), fixture.attempts);
    fixture.tick(2_000L);
    assertEquals(List.of(2_000L), fixture.attempts);

    fixture.tick(2_049L);
    assertEquals(List.of(2_000L), fixture.attempts);
    fixture.tick(2_050L);
    assertEquals(List.of(2_000L, 2_050L), fixture.attempts);
    fixture.tick(2_149L);
    assertEquals(List.of(2_000L, 2_050L), fixture.attempts);
    fixture.tick(2_150L);
    assertEquals(List.of(2_000L, 2_050L, 2_150L), fixture.attempts);
    fixture.tick(2_349L);
    assertEquals(List.of(2_000L, 2_050L, 2_150L), fixture.attempts);
    fixture.tick(2_350L);
    assertEquals(List.of(2_000L, 2_050L, 2_150L, 2_350L), fixture.attempts);
    fixture.tick(2_599L);
    assertEquals(List.of(2_000L, 2_050L, 2_150L, 2_350L), fixture.attempts);
    fixture.tick(2_600L);
    assertEquals(List.of(2_000L, 2_050L, 2_150L, 2_350L, 2_600L), fixture.attempts);
    fixture.tick(2_849L);
    assertEquals(5, fixture.attempts.size());
    fixture.tick(2_850L);
    assertEquals(6, fixture.attempts.size());
    assertEquals(2_850L, fixture.attempts.get(5));

    fixture.tick(3_500L);
    assertEquals(6, fixture.attempts.size());
  }

  private static void enumerationFailureKeepsBaselineAndDoesNotTrigger() {
    Fixture fixture = new Fixture(DEBOUNCE);
    fixture.setInterfaces(List.of(wifi("192.168.1.10")));
    fixture.tick(0L);

    fixture.failing.set(true);
    fixture.tick(1_000L);
    fixture.tick(2_000L);
    fixture.tick(10_000L);
    assertEquals(List.of(), fixture.attempts);
    assertTrue(fixture.log.warnContains("enumeration failed"), "expected enumeration warning");

    fixture.failing.set(false);
    fixture.tick(11_000L);
    assertEquals(List.of(), fixture.attempts);

    fixture.setInterfaces(List.of(wifi("192.168.1.20")));
    fixture.tick(12_000L);
    fixture.tick(14_000L);
    assertEquals(List.of(14_000L), fixture.attempts);
  }

  private static void closeIgnoresLaterTicks() {
    Fixture fixture = new Fixture(0L);
    fixture.setInterfaces(List.of(wifi("192.168.1.10")));
    fixture.tick(0L);
    fixture.loop.close();

    fixture.setInterfaces(List.of(wifi("192.168.1.20")));
    fixture.tick(1_000L);
    fixture.tick(2_000L);
    assertEquals(List.of(), fixture.attempts);
  }

  private static void validatesInputs() {
    Fixture fixture = new Fixture(DEBOUNCE);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new NetworkChangeReconnect(
                null,
                ignored -> {},
                new NetworkChangeReconnect.Config(
                    fixture.now::get,
                    () -> 0.0,
                    ReconnectBackoff.defaults(),
                    DEBOUNCE,
                    ReconnectLog.NONE)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new NetworkChangeReconnect(
                () -> List.of(),
                null,
                new NetworkChangeReconnect.Config(
                    fixture.now::get,
                    () -> 0.0,
                    ReconnectBackoff.defaults(),
                    DEBOUNCE,
                    ReconnectLog.NONE)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new NetworkChangeReconnect(
                () -> List.of(),
                ignored -> {},
                new NetworkChangeReconnect.Config(
                    fixture.now::get,
                    () -> 0.0,
                    ReconnectBackoff.defaults(),
                    -1L,
                    ReconnectLog.NONE)));
    assertThrows(IllegalArgumentException.class, () -> fixture.loop.tick(-1L));
  }

  private static LocalInterface wifi(String address) {
    return new LocalInterface(InterfaceKind.WIFI, "wlan0", List.of(address));
  }

  private static final class Fixture {
    final AtomicLong now = new AtomicLong();
    final AtomicBoolean failing = new AtomicBoolean();
    final List<LocalInterface> interfaces = new ArrayList<>();
    final List<Long> attempts = new ArrayList<>();
    final RecordingLog log = new RecordingLog();
    ReconnectBackoff backoff = ReconnectBackoff.defaults();
    double jitter = 0.0;
    int maxFailures;
    int failures;
    final long debounceMillis;
    NetworkChangeReconnect loop;

    Fixture(long debounceMillis) {
      this.debounceMillis = debounceMillis;
      this.loop =
          new NetworkChangeReconnect(
              () -> {
                if (failing.get()) {
                  throw new IOException("interface read failed");
                }
                return List.copyOf(interfaces);
              },
              nowValue -> {
                attempts.add(nowValue);
                if (failures < maxFailures) {
                  failures++;
                  throw new IllegalStateException("reconnect failed");
                }
              },
              new NetworkChangeReconnect.Config(
                  now::get,
                  () -> jitter,
                  backoff,
                  debounceMillis,
                  log));
    }

    void rebuild() {
      failures = 0;
      attempts.clear();
      this.loop =
          new NetworkChangeReconnect(
              () -> {
                if (failing.get()) {
                  throw new IOException("interface read failed");
                }
                return List.copyOf(interfaces);
              },
              nowValue -> {
                attempts.add(nowValue);
                if (failures < maxFailures) {
                  failures++;
                  throw new IllegalStateException("reconnect failed");
                }
              },
              new NetworkChangeReconnect.Config(
                  now::get,
                  () -> jitter,
                  backoff,
                  debounceMillis,
                  log));
    }

    void setInterfaces(List<LocalInterface> current) {
      interfaces.clear();
      interfaces.addAll(current);
    }

    void tick(long at) {
      now.set(at);
      loop.tick();
    }
  }

  private static final class RecordingLog implements ReconnectLog {
    final List<String> infos = new ArrayList<>();
    final List<String> warns = new ArrayList<>();

    @Override
    public void info(String message) {
      infos.add(message);
    }

    @Override
    public void warn(String message) {
      warns.add(message);
    }

    boolean warnContains(String fragment) {
      return warns.stream().anyMatch(line -> line.contains(fragment));
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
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
}
