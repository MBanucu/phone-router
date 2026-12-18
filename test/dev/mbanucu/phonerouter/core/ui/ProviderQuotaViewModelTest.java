package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** JVM tests for the Android-free provider quota meter view model. */
public final class ProviderQuotaViewModelTest {
  public static void main(String[] args) {
    emptySnapshotShowsNoProviders();
    rendersActiveUsageAndUnknownQuotaWithCapabilityNotes();
    unregisteredProviderShowsUnknownLifetimeAndQuota();
    formatsMinuteAndSecondLifetimes();
    snapshotSortsEntriesByProvider();
    rejectsInvalidEntries();
    System.out.println("PASS ProviderQuotaViewModelTest");
  }

  private static void emptySnapshotShowsNoProviders() {
    ProviderQuotaViewModel viewModel = new ProviderQuotaViewModel();

    assertEquals("No tunnel providers", viewModel.view());
  }

  private static void rendersActiveUsageAndUnknownQuotaWithCapabilityNotes() {
    ProviderQuotaViewModel viewModel = new ProviderQuotaViewModel();
    viewModel.replace(
        new ProviderQuotaSnapshot(
            List.of(
                new ProviderQuotaEntry(
                    "pinggy",
                    2,
                    Optional.of(
                        new TunnelCapabilities(
                            EnumSet.of(TunnelProtocol.HTTP),
                            AddressShape.PUBLIC_URL,
                            Optional.of(Duration.ofMinutes(60)),
                            true,
                            true,
                            Set.of(TunnelAuth.SSH_KEY),
                            RunnerRequirement.ssh(),
                            "60 min free, screening page"))))));

    assertEquals(
        String.join(
            "\n",
            "pinggy",
            "active: 2",
            "lifetime: 1h",
            "quota: unknown (60 min free, screening page)"),
        viewModel.view());
  }

  private static void unregisteredProviderShowsUnknownLifetimeAndQuota() {
    ProviderQuotaViewModel viewModel = new ProviderQuotaViewModel();
    viewModel.replace(
        new ProviderQuotaSnapshot(
            List.of(new ProviderQuotaEntry("bore", 1, Optional.empty()))));

    assertEquals(
        String.join("\n", "bore", "active: 1", "lifetime: unknown", "quota: unknown"),
        viewModel.view());
  }

  private static void formatsMinuteAndSecondLifetimes() {
    ProviderQuotaViewModel viewModel = new ProviderQuotaViewModel();
    viewModel.replace(
        new ProviderQuotaSnapshot(
            List.of(
                new ProviderQuotaEntry(
                    "serveo", 0, Optional.of(capabilities(Duration.ofMinutes(10), "anon 10 min"))),
                new ProviderQuotaEntry(
                    "short", 0, Optional.of(capabilities(Duration.ofSeconds(90), "90 s"))))));

    String text = viewModel.view();

    assertContains("serveo\nactive: 0\nlifetime: 10m\nquota: unknown (anon 10 min)", text);
    assertContains("short\nactive: 0\nlifetime: 90s\nquota: unknown (90 s)", text);
  }

  private static void snapshotSortsEntriesByProvider() {
    ProviderQuotaViewModel viewModel = new ProviderQuotaViewModel();
    viewModel.replace(
        new ProviderQuotaSnapshot(
            List.of(
                new ProviderQuotaEntry("zrok", 0, Optional.empty()),
                new ProviderQuotaEntry("cloudflare-quick", 3, Optional.empty()))));

    String text = viewModel.view();

    assertEquals(true, text.startsWith("cloudflare-quick\n"));
    assertEquals(true, text.indexOf("zrok") > text.indexOf("cloudflare-quick"));
  }

  private static void rejectsInvalidEntries() {
    assertThrows(
        IllegalArgumentException.class, () -> new ProviderQuotaEntry(" ", 0, Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ProviderQuotaEntry("pinggy", -1, Optional.empty()));
  }

  private static TunnelCapabilities capabilities(Duration lifetime, String quotaNotes) {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP),
        AddressShape.PUBLIC_URL,
        Optional.of(lifetime),
        true,
        false,
        Set.of(TunnelAuth.NONE),
        RunnerRequirement.binary("serveo"),
        quotaNotes);
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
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
