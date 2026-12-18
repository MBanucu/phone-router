package dev.mbanucu.phonerouter.core.shortcut;

import java.util.Map;

/** JVM tests for the DNS-SD advertisement model and its minimal TXT records. */
public final class MdnsAdvertisementTest {
  public static void main(String[] args) {
    directoryAdvertisementCarriesOnlyTheServiceTypeAndRole();
    shortcutAdvertisementCarriesOnlyRoleAndService();
    rejectsInvalidPortsAndServiceLabels();
    System.out.println("PASS MdnsAdvertisementTest");
  }

  private static void directoryAdvertisementCarriesOnlyTheServiceTypeAndRole() {
    ServiceAdvertisement advertisement = ServiceAdvertisement.directory(8787);
    assertEquals("phone-router", advertisement.instance());
    assertEquals("_phone-router._tcp", advertisement.serviceType());
    assertEquals(8787, advertisement.port());
    assertEquals(Map.of("role", "directory"), advertisement.txt());
    assertTrue(advertisement.txt().size() == 1, "directory TXT must be minimal");
  }

  private static void shortcutAdvertisementCarriesOnlyRoleAndService() {
    ServiceAdvertisement advertisement = ServiceAdvertisement.shortcut("herdr", 7681);
    assertEquals("phone-router-herdr", advertisement.instance());
    assertEquals("_phone-router._tcp", advertisement.serviceType());
    assertEquals(7681, advertisement.port());
    assertEquals(Map.of("role", "service", "service", "herdr"), advertisement.txt());
    assertEquals(advertisement, ServiceAdvertisement.shortcut("herdr", 7681));
    assertTrue(
        Map.of("role", "service", "service", "herdr").equals(advertisement.txt()),
        "shortcut TXT must contain only role and service");
    assertThrows(
        UnsupportedOperationException.class, () -> advertisement.txt().put("token", "secret"));
    String rendered = advertisement.toString();
    assertFalse(rendered.contains("192.168."), "advertisement must not carry candidates");
    assertFalse(rendered.contains("token"), "advertisement must not carry tokens");
  }

  private static void rejectsInvalidPortsAndServiceLabels() {
    assertThrows(IllegalArgumentException.class, () -> ServiceAdvertisement.directory(0));
    assertThrows(IllegalArgumentException.class, () -> ServiceAdvertisement.directory(65_536));
    assertThrows(IllegalArgumentException.class, () -> ServiceAdvertisement.shortcut(null, 8787));
    assertThrows(IllegalArgumentException.class, () -> ServiceAdvertisement.shortcut("", 8787));
    assertThrows(
        IllegalArgumentException.class, () -> ServiceAdvertisement.shortcut("bad/service", 8787));
    assertThrows(
        IllegalArgumentException.class, () -> ServiceAdvertisement.shortcut("bad service", 8787));
    assertThrows(
        IllegalArgumentException.class, () -> ServiceAdvertisement.shortcut("bad\nservice", 8787));
    assertThrows(
        IllegalArgumentException.class, () -> ServiceAdvertisement.shortcut("a".repeat(51), 8787));
    assertThrows(IllegalArgumentException.class, () -> ServiceAdvertisement.shortcut("herdr", 0));
    assertThrows(
        IllegalArgumentException.class, () -> ServiceAdvertisement.shortcut("herdr", 65_536));
    assertEquals("phone-router-herdr_2", ServiceAdvertisement.shortcut("herdr_2", 8787).instance());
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
