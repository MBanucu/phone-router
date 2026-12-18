package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.Optional;

/** JVM tests for the provider lifetime table and the acquire-time rotation formula. */
public final class ProviderLifetimeTableTest {
  private static final long ISSUED_AT = 1_700_000_000_000L;

  public static void main(String[] args) {
    tableListsFixedLifetimesForEveryProvider();
    tableAgreesWithImplementedRunnerCapabilities();
    acquireAfterIsMaxOfFiveMinuteLeadAndEightyFivePercent();
    acquireAtAddsTheFormulaOffsetToIssueTime();
    invalidInputsAreRejected();
    System.out.println("PASS ProviderLifetimeTableTest");
  }

  private static void tableListsFixedLifetimesForEveryProvider() {
    assertEquals(Optional.empty(), ProviderLifetimeTable.lifetime(TunnelProvider.CLOUDFLARE_QUICK));
    assertEquals(
        Optional.of(Duration.ofMinutes(60)), ProviderLifetimeTable.lifetime(TunnelProvider.PINGGY));
    assertEquals(Optional.empty(), ProviderLifetimeTable.lifetime(TunnelProvider.LOCALHOST_RUN));
    assertEquals(
        Optional.of(Duration.ofMinutes(10)), ProviderLifetimeTable.lifetime(TunnelProvider.SERVEO));
    assertEquals(Optional.empty(), ProviderLifetimeTable.lifetime(TunnelProvider.BORE));
    assertEquals(Optional.empty(), ProviderLifetimeTable.lifetime(TunnelProvider.ZROK));
    assertEquals(Optional.empty(), ProviderLifetimeTable.lifetime(TunnelProvider.TAILSCALE_FUNNEL));
    assertEquals(Optional.empty(), ProviderLifetimeTable.lifetime(TunnelProvider.TAILSCALE_SERVE));
    assertEquals(Optional.empty(), ProviderLifetimeTable.lifetime(TunnelProvider.NGROK_DIRECT));

    for (TunnelProvider provider : TunnelProvider.values()) {
      if (provider != TunnelProvider.AUTO) {
        assertTrue(
            ProviderLifetimeTable.lifetime(provider) != null,
            "table covers " + provider.wireValue());
      }
    }
  }

  private static void tableAgreesWithImplementedRunnerCapabilities() {
    assertMatchesRunner(new CloudflaredRunner());
    assertMatchesRunner(PinggyRunner.http(System::currentTimeMillis));
    assertMatchesRunner(new LocalhostRunRunner());
    assertMatchesRunner(new ServeoRunner());
    assertMatchesRunner(TailscaleServeRunner.http());
    assertMatchesRunner(new ZrokRunner());
  }

  private static void assertMatchesRunner(TunnelProviderPlugin plugin) {
    assertEquals(plugin.capabilities().lifetime(), ProviderLifetimeTable.lifetime(plugin.id()));
  }

  private static void acquireAfterIsMaxOfFiveMinuteLeadAndEightyFivePercent() {
    assertEquals(
        Duration.ofMinutes(55), ProviderLifetimeTable.acquireAfter(Duration.ofMinutes(60)));
    assertEquals(
        Duration.ofMinutes(8).plusSeconds(30),
        ProviderLifetimeTable.acquireAfter(Duration.ofMinutes(10)));
    assertEquals(
        Duration.ofMinutes(1).plusSeconds(42),
        ProviderLifetimeTable.acquireAfter(Duration.ofMinutes(2)));
    assertEquals(
        Duration.ofMinutes(17), ProviderLifetimeTable.acquireAfter(Duration.ofMinutes(20)));
    assertEquals(
        Duration.ofMinutes(35), ProviderLifetimeTable.acquireAfter(Duration.ofMinutes(40)));
    assertEquals(
        Duration.ofHours(23).plusMinutes(55),
        ProviderLifetimeTable.acquireAfter(Duration.ofHours(24)));
    assertEquals(
        Duration.ofMinutes(28).plusSeconds(20),
        ProviderLifetimeTable.acquireAfter(Duration.ofSeconds(2000)));

    assertEquals(
        Optional.of(Duration.ofMinutes(55)),
        ProviderLifetimeTable.acquireAfter(TunnelProvider.PINGGY));
    assertEquals(
        Optional.of(Duration.ofMinutes(8).plusSeconds(30)),
        ProviderLifetimeTable.acquireAfter(TunnelProvider.SERVEO));
    assertEquals(
        Optional.empty(), ProviderLifetimeTable.acquireAfter(TunnelProvider.CLOUDFLARE_QUICK));
  }

  private static void acquireAtAddsTheFormulaOffsetToIssueTime() {
    assertEquals(
        ISSUED_AT + Duration.ofMinutes(55).toMillis(),
        ProviderLifetimeTable.acquireAt(ISSUED_AT, Duration.ofMinutes(60)));
    assertEquals(
        ISSUED_AT + Duration.ofMinutes(8).plusSeconds(30).toMillis(),
        ProviderLifetimeTable.acquireAt(ISSUED_AT, Duration.ofMinutes(10)));
    assertEquals(
        ISSUED_AT + Duration.ofMinutes(1).plusSeconds(42).toMillis(),
        ProviderLifetimeTable.acquireAt(ISSUED_AT, Duration.ofMinutes(2)));
  }

  private static void invalidInputsAreRejected() {
    IllegalArgumentException nullLifetime =
        assertThrows(
            IllegalArgumentException.class,
            () -> ProviderLifetimeTable.acquireAfter((Duration) null));
    assertContains("lifetime", nullLifetime.getMessage());

    IllegalArgumentException zeroLifetime =
        assertThrows(
            IllegalArgumentException.class,
            () -> ProviderLifetimeTable.acquireAfter(Duration.ZERO));
    assertContains("lifetime", zeroLifetime.getMessage());

    IllegalArgumentException negativeLifetime =
        assertThrows(
            IllegalArgumentException.class,
            () -> ProviderLifetimeTable.acquireAt(ISSUED_AT, Duration.ofSeconds(-1)));
    assertContains("lifetime", negativeLifetime.getMessage());

    IllegalArgumentException negativeIssuedAt =
        assertThrows(
            IllegalArgumentException.class,
            () -> ProviderLifetimeTable.acquireAt(-1L, Duration.ofMinutes(10)));
    assertContains("issuedAt", negativeIssuedAt.getMessage());

    IllegalArgumentException nullProvider =
        assertThrows(IllegalArgumentException.class, () -> ProviderLifetimeTable.lifetime(null));
    assertContains("provider", nullProvider.getMessage());

    IllegalArgumentException auto =
        assertThrows(
            IllegalArgumentException.class,
            () -> ProviderLifetimeTable.lifetime(TunnelProvider.AUTO));
    assertContains("AUTO", auto.getMessage());

    IllegalArgumentException autoAcquire =
        assertThrows(
            IllegalArgumentException.class,
            () -> ProviderLifetimeTable.acquireAfter(TunnelProvider.AUTO));
    assertContains("AUTO", autoAcquire.getMessage());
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

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
