package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.List;
import java.util.Optional;

/** JVM tests for the overlap lookup response across two endpoint generations. */
public final class OverlapResponseTest {
  public static void main(String[] args) {
    newerGenerationBecomesPrimary();
    argumentOrderDoesNotMatter();
    serializesPrimaryFallbackAndRetireAfter();
    rejectsEqualGenerations();
    rejectsDifferentServices();
    System.out.println("PASS OverlapResponseTest");
  }

  private static void newerGenerationBecomesPrimary() {
    Endpoint older = endpoint("herdr", 1, "https://old.trycloudflare.com", 10_000L, 70_000L);
    Endpoint newer = endpoint("herdr", 2, "https://new.trycloudflare.com", 20_000L, 90_000L);

    OverlapResponse response = OverlapResponse.between(older, newer);

    assertEquals("https://new.trycloudflare.com", response.primary());
    assertEquals("https://old.trycloudflare.com", response.fallback());
    assertEquals(70_000L, response.retireAfter());
  }

  private static void argumentOrderDoesNotMatter() {
    Endpoint older = endpoint("herdr", 1, "https://old.trycloudflare.com", 10_000L, 70_000L);
    Endpoint newer = endpoint("herdr", 2, "https://new.trycloudflare.com", 20_000L, 90_000L);

    OverlapResponse response = OverlapResponse.between(newer, older);

    assertEquals("https://new.trycloudflare.com", response.primary());
    assertEquals("https://old.trycloudflare.com", response.fallback());
    assertEquals(70_000L, response.retireAfter());
  }

  private static void serializesPrimaryFallbackAndRetireAfter() {
    Endpoint older = endpoint("herdr", 1, "https://old.trycloudflare.com", 10_000L, 70_000L);
    Endpoint newer = endpoint("herdr", 2, "https://new.trycloudflare.com", 20_000L, 90_000L);

    OverlapResponse response = OverlapResponse.between(older, newer);

    assertEquals(
        "{\"primary\":\"https://new.trycloudflare.com\","
            + "\"fallback\":\"https://old.trycloudflare.com\",\"retireAfter\":70000}",
        response.toJson());
  }

  private static void rejectsEqualGenerations() {
    Endpoint first = endpoint("herdr", 1, "https://one.trycloudflare.com", 10_000L, 70_000L);
    Endpoint second = endpoint("herdr", 1, "https://two.trycloudflare.com", 20_000L, 90_000L);

    assertThrows(IllegalArgumentException.class, () -> OverlapResponse.between(first, second));
  }

  private static void rejectsDifferentServices() {
    Endpoint herdr = endpoint("herdr", 1, "https://herdr.trycloudflare.com", 10_000L, 70_000L);
    Endpoint ssh = endpoint("ssh", 2, "https://ssh.trycloudflare.com", 20_000L, 90_000L);

    assertThrows(IllegalArgumentException.class, () -> OverlapResponse.between(herdr, ssh));
  }

  private static Endpoint endpoint(
      String service, long generation, String address, long issuedAt, long expiresAt) {
    return new Endpoint(
        service,
        "nixos",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SERVICE,
        address,
        generation,
        issuedAt,
        expiresAt,
        EndpointHealth.HEALTHY,
        expiresAt,
        Optional.empty(),
        List.of());
  }

  private static void assertThrows(Class<? extends Throwable> type, Runnable action) {
    try {
      action.run();
    } catch (Throwable thrown) {
      if (type.isInstance(thrown)) {
        return;
      }
      throw new AssertionError(
          "expected <" + type.getSimpleName() + "> but got <" + thrown + ">", thrown);
    }
    throw new AssertionError("expected <" + type.getSimpleName() + "> but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
