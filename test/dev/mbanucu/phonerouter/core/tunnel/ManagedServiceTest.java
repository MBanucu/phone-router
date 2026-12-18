package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** JVM tests for phone-managed service config JSON and validation. */
public final class ManagedServiceTest {
  public static void main(String[] args) {
    jsonRoundTrips();
    autoStrategySerializesEmptyPreferences();
    invalidFieldsAreRejected();
    System.out.println("PASS ManagedServiceTest");
  }

  private static void jsonRoundTrips() {
    ManagedService service =
        new ManagedService(
            "herdr",
            7681,
            new ProviderStrategy(
                List.of(TunnelProvider.PINGGY),
                new ProviderConstraints(
                    TunnelProtocol.HTTP, Optional.of(Duration.ofMinutes(30)), true)));

    String json = service.toJson();

    assertEquals(
        "{\"service\":\"herdr\",\"localPort\":7681,"
            + "\"strategy\":{\"prefer\":[\"pinggy\"],"
            + "\"constraints\":{\"protocol\":\"http\","
            + "\"requiredLifetimeSeconds\":1800,\"noInterstitial\":true}}}",
        json);
    assertEquals(service, ManagedService.fromJson(json));
  }

  private static void autoStrategySerializesEmptyPreferences() {
    ManagedService service =
        new ManagedService(
            "api",
            9000,
            ProviderStrategy.auto(
                new ProviderConstraints(TunnelProtocol.TCP, Optional.empty(), false)));

    String json = service.toJson();

    assertEquals(
        "{\"service\":\"api\",\"localPort\":9000,"
            + "\"strategy\":{\"prefer\":[],"
            + "\"constraints\":{\"protocol\":\"tcp\",\"noInterstitial\":false}}}",
        json);
    assertEquals(service, ManagedService.fromJson(json));
  }

  private static void invalidFieldsAreRejected() {
    ProviderStrategy strategy =
        ProviderStrategy.auto(
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false));

    IllegalArgumentException blankService =
        assertThrows(IllegalArgumentException.class, () -> new ManagedService(" ", 8080, strategy));
    assertContains("service", blankService.getMessage());

    IllegalArgumentException slashService =
        assertThrows(
            IllegalArgumentException.class, () -> new ManagedService("a/b", 8080, strategy));
    assertContains("service", slashService.getMessage());

    IllegalArgumentException zeroPort =
        assertThrows(IllegalArgumentException.class, () -> new ManagedService("api", 0, strategy));
    assertContains("localPort", zeroPort.getMessage());

    IllegalArgumentException highPort =
        assertThrows(
            IllegalArgumentException.class, () -> new ManagedService("api", 65536, strategy));
    assertContains("localPort", highPort.getMessage());

    IllegalArgumentException nullStrategy =
        assertThrows(IllegalArgumentException.class, () -> new ManagedService("api", 8080, null));
    assertContains("strategy", nullStrategy.getMessage());

    assertThrows(
        IllegalArgumentException.class,
        () -> ManagedService.fromJson("{\"service\":\"api\",\"localPort\":8080}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ManagedService.fromJson(
                "{\"service\":\"api\",\"localPort\":70000,"
                    + "\"strategy\":{\"constraints\":{\"protocol\":\"http\"}}}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ManagedService.fromJson(
                "{\"service\":\"api\",\"localPort\":\"8080\","
                    + "\"strategy\":{\"constraints\":{\"protocol\":\"http\"}}}"));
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

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
