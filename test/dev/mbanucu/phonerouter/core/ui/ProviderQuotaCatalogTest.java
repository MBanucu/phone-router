package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.BuiltInTunnelProviders;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for joining provider capabilities with active endpoint usage. */
public final class ProviderQuotaCatalogTest {
  private static final long ISSUED_AT = 1_700_000_000_000L;
  private static final long EXPIRES_AT = ISSUED_AT + 300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-quota-catalog-test");
    try {
      countsActiveEndpointsPerProviderAndMarksUnknowns(directory.resolve("quota.db"));
      marksProviderHealthFromEndpoints(directory.resolve("health.db"));
      refreshesUsageWhenEndpointsChange(directory.resolve("live.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS ProviderQuotaCatalogTest");
  }

  private static void countsActiveEndpointsPerProviderAndMarksUnknowns(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    fixture.endpoints.flip(endpoint("herdr", TunnelProvider.CLOUDFLARE_QUICK));
    fixture.endpoints.flip(endpoint("docs", TunnelProvider.CLOUDFLARE_QUICK));
    fixture.endpoints.flip(endpoint("ssh", TunnelProvider.BORE));

    ProviderQuotaSnapshot snapshot = fixture.catalog.snapshot();

    ProviderQuotaEntry cloudflare = entry(snapshot, "cloudflare-quick");
    assertEquals(2, cloudflare.activeServices());
    assertEquals(EndpointHealth.HEALTHY, cloudflare.health());
    assertEquals(true, cloudflare.capabilities().isPresent());
    assertContains("no account", cloudflare.capabilities().orElseThrow().quotaNotes());
    ProviderQuotaEntry bore = entry(snapshot, "bore");
    assertEquals(1, bore.activeServices());
    assertEquals(Optional.empty(), bore.capabilities());
    ProviderQuotaEntry zrok = entry(snapshot, "zrok");
    assertEquals(0, zrok.activeServices());
    assertEquals(EndpointHealth.UNKNOWN, zrok.health());
    assertEquals(true, zrok.capabilities().isPresent());
    ProviderQuotaEntry pinggy = entry(snapshot, "pinggy");
    assertEquals(true, pinggy.capabilities().orElseThrow().supportsProtocol(TunnelProtocol.HTTP));
    assertEquals(true, pinggy.capabilities().orElseThrow().supportsProtocol(TunnelProtocol.TCP));
    assertContains(
        "zrok", snapshot.entries().stream().map(ProviderQuotaEntry::provider).toList().toString());
  }

  private static void marksProviderHealthFromEndpoints(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    fixture.endpoints.flip(
        endpoint("herdr", TunnelProvider.CLOUDFLARE_QUICK, EndpointHealth.UNHEALTHY));

    ProviderQuotaEntry cloudflare = entry(fixture.catalog.snapshot(), "cloudflare-quick");

    assertEquals(1, cloudflare.activeServices());
    assertEquals(EndpointHealth.UNHEALTHY, cloudflare.health());
  }

  private static void refreshesUsageWhenEndpointsChange(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    ProviderQuotaViewModel viewModel = new ProviderQuotaViewModel();
    viewModel.replace(fixture.catalog.snapshot());
    assertContains("cloudflare-quick\nactive: 0\n", viewModel.view());

    fixture.endpoints.flip(endpoint("herdr", TunnelProvider.CLOUDFLARE_QUICK));
    viewModel.replace(fixture.catalog.snapshot());
    assertContains("cloudflare-quick\nactive: 1\n", viewModel.view());
    assertContains("quota: unknown (", viewModel.view());
  }

  private static ProviderQuotaEntry entry(ProviderQuotaSnapshot snapshot, String provider) {
    return snapshot.entries().stream()
        .filter(entry -> entry.provider().equals(provider))
        .findFirst()
        .orElseThrow(() -> new AssertionError("missing provider entry: " + provider));
  }

  private static Endpoint endpoint(String service, TunnelProvider provider) {
    return endpoint(service, provider, EndpointHealth.HEALTHY);
  }

  private static Endpoint endpoint(String service, TunnelProvider provider, EndpointHealth health) {
    return new Endpoint(
        service,
        "laptop-agent",
        provider,
        TunnelOwner.SUPERVISED,
        "https://" + service + ".example.com",
        1,
        ISSUED_AT,
        EXPIRES_AT,
        health,
        EXPIRES_AT,
        Optional.empty(),
        List.of());
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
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

  private static final class Fixture {
    private final SqliteEndpointDao endpoints;
    private final ProviderQuotaCatalog catalog;

    private Fixture(SqliteEndpointDao endpoints, ProviderQuotaCatalog catalog) {
      this.endpoints = endpoints;
      this.catalog = catalog;
    }

    private static Fixture open(Path databaseFile) {
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
      TunnelProviderRegistry registry =
          BuiltInTunnelProviders.registry(databaseFile.resolveSibling("known_hosts"));
      return new Fixture(endpoints, new ProviderQuotaCatalog(registry, endpoints));
    }
  }
}
