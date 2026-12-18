package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** JVM tests for per-service provider strategy selection, filtering and audit logging. */
public final class ProviderSelectionTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 3_600_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-provider-selection-test");
    try {
      preferredOrderPicksFirstViableProvider(directory.resolve("preference.db"));
      browserConstraintRejectsInterstitialProvider(directory.resolve("browser.db"));
      lifetimeNeedRejectsShortLivedProvider(directory.resolve("lifetime.db"));
      sshConstraintSelectsTcpProvider(directory.resolve("ssh.db"));
      selectorPicksTcpVariantForTcpConstraint(directory.resolve("tcp-variant.db"));
      selectorSeesCreatedFactoryPluginHealth(directory.resolve("live-health.db"));
      failoverWalksViableProvidersInOrder(directory.resolve("failover.db"));
      autoSelectsFirstViableProviderInRegistryOrder(directory.resolve("auto.db"));
      unhealthyAndExhaustedQuotaProvidersAreSkipped(directory.resolve("availability.db"));
      unregisteredProviderIsSkippedWithReason(directory.resolve("unregistered.db"));
      excludedProviderIsSkippedWithReason(directory.resolve("excluded.db"));
      noViableProviderLogsReason(directory.resolve("none.db"));
      selectionDecisionIsAuditedWithReason(directory.resolve("audit.db"));
      strategyJsonRoundTrips(directory.resolve("json.db"));
      invalidStrategiesAndConstraintsAreRejected(directory.resolve("invalid.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS ProviderSelectionTest");
  }

  private static void preferredOrderPicksFirstViableProvider(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareQuickCapabilities());
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.register(TunnelProvider.SERVEO, serveoCapabilities());

    ProviderStrategy strategy =
        strategy(
            List.of(TunnelProvider.PINGGY, TunnelProvider.SERVEO, TunnelProvider.CLOUDFLARE_QUICK),
            http(Duration.ofMinutes(30), true));
    ProviderSelection selection = fixture.select("herdr", strategy);

    assertEquals(Optional.of(TunnelProvider.CLOUDFLARE_QUICK), selection.chosen());
    assertEquals(
        "selected cloudflare-quick; skipped pinggy (browser interstitial),"
            + " serveo (lifetime shorter than PT30M)",
        selection.reason());
  }

  private static void browserConstraintRejectsInterstitialProvider(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.register(TunnelProvider.SERVEO, serveoCapabilities());

    ProviderSelection allowed =
        fixture.select("api", strategy(List.of(TunnelProvider.PINGGY), http(Duration.ZERO, false)));
    ProviderSelection browser =
        fixture.select(
            "site",
            strategy(
                List.of(TunnelProvider.PINGGY, TunnelProvider.SERVEO),
                http(Duration.ofMinutes(30), true)));

    assertEquals(Optional.of(TunnelProvider.PINGGY), allowed.chosen());
    assertEquals(Optional.empty(), browser.chosen());
    assertEquals(
        "no viable provider; skipped pinggy (browser interstitial),"
            + " serveo (lifetime shorter than PT30M)",
        browser.reason());
  }

  private static void lifetimeNeedRejectsShortLivedProvider(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.SERVEO, serveoCapabilities());
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareQuickCapabilities());

    ProviderSelection selection =
        fixture.select(
            "api",
            strategy(
                List.of(TunnelProvider.SERVEO, TunnelProvider.CLOUDFLARE_QUICK),
                http(Duration.ofMinutes(30), false)));

    assertEquals(Optional.of(TunnelProvider.CLOUDFLARE_QUICK), selection.chosen());
    assertEquals(
        "selected cloudflare-quick; skipped serveo (lifetime shorter than PT30M)",
        selection.reason());
  }

  private static void sshConstraintSelectsTcpProvider(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareQuickCapabilities());
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.register(TunnelProvider.BORE, boreCapabilities());

    ProviderSelection selection =
        fixture.select(
            "ssh",
            strategy(
                List.of(
                    TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY, TunnelProvider.BORE),
                new ProviderConstraints(
                    TunnelProtocol.TCP, Optional.of(Duration.ofMinutes(60)), false)));

    assertEquals(Optional.of(TunnelProvider.PINGGY), selection.chosen());
    assertEquals(List.of(TunnelProvider.PINGGY, TunnelProvider.BORE), selection.viableProviders());
    assertEquals(
        "selected pinggy; skipped cloudflare-quick (protocol tcp unsupported)", selection.reason());
  }

  private static void selectorPicksTcpVariantForTcpConstraint(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.registerFactory(() -> new FakeTunnelProvider(TunnelProvider.PINGGY, httpOnlyPinggy()));
    fixture.registerFactory(() -> new FakeTunnelProvider(TunnelProvider.PINGGY, tcpOnlyPinggy()));

    ProviderSelection selection =
        fixture.select(
            "ssh",
            strategy(
                List.of(TunnelProvider.PINGGY),
                new ProviderConstraints(
                    TunnelProtocol.TCP, Optional.of(Duration.ofMinutes(60)), false)));

    assertEquals(Optional.of(TunnelProvider.PINGGY), selection.chosen());
    assertEquals(List.of(TunnelProvider.PINGGY), selection.viableProviders());
    assertEquals("selected pinggy", selection.reason());
  }

  private static void selectorSeesCreatedFactoryPluginHealth(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.registerFactory(() -> new FakeTunnelProvider(TunnelProvider.PINGGY, httpOnlyPinggy()));
    TunnelProviderPlugin live = fixture.registry.create(TunnelProvider.PINGGY, TunnelProtocol.HTTP);
    ((FakeTunnelProvider) live).setHealth(EndpointHealth.UNHEALTHY);

    ProviderSelection selection =
        fixture.select("api", strategy(List.of(TunnelProvider.PINGGY), http(Duration.ZERO, false)));

    assertEquals(Optional.empty(), selection.chosen());
    assertContains("pinggy (unhealthy)", selection.reason());
  }

  private static void failoverWalksViableProvidersInOrder(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.register(TunnelProvider.SERVEO, serveoCapabilities());
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareQuickCapabilities());
    ProviderStrategy strategy =
        strategy(
            List.of(TunnelProvider.PINGGY, TunnelProvider.SERVEO, TunnelProvider.CLOUDFLARE_QUICK),
            http(Duration.ofMinutes(30), false));

    ProviderSelection first = fixture.select("api", strategy);
    fixture.markHealth(TunnelProvider.PINGGY, EndpointHealth.UNHEALTHY);
    ProviderSelection afterFailure = fixture.select("api", strategy);

    assertEquals(
        List.of(TunnelProvider.PINGGY, TunnelProvider.CLOUDFLARE_QUICK), first.viableProviders());
    assertEquals(Optional.of(TunnelProvider.PINGGY), first.chosen());
    assertEquals(Optional.of(TunnelProvider.CLOUDFLARE_QUICK), afterFailure.chosen());
    assertEquals(
        "selected cloudflare-quick; skipped pinggy (unhealthy),"
            + " serveo (lifetime shorter than PT30M)",
        afterFailure.reason());
  }

  private static void autoSelectsFirstViableProviderInRegistryOrder(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    FakeTunnelProvider serveo = fixture.register(TunnelProvider.SERVEO, serveoCapabilities());
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareQuickCapabilities());

    ProviderSelection selection =
        fixture.select("site", ProviderStrategy.auto(http(Duration.ofMinutes(30), true)));

    assertEquals(EndpointHealth.UNKNOWN, serveo.health());
    assertEquals(Optional.of(TunnelProvider.CLOUDFLARE_QUICK), selection.chosen());
    assertEquals(
        "selected cloudflare-quick; skipped pinggy (browser interstitial),"
            + " serveo (lifetime shorter than PT30M)",
        selection.reason());
  }

  private static void unhealthyAndExhaustedQuotaProvidersAreSkipped(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    fixture.register(TunnelProvider.SERVEO, serveoCapabilities());
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareQuickCapabilities());
    fixture.markHealth(TunnelProvider.PINGGY, EndpointHealth.UNHEALTHY);
    fixture.markQuotaExhausted(TunnelProvider.SERVEO);

    ProviderSelection selection =
        fixture.select(
            "api",
            strategy(
                List.of(
                    TunnelProvider.PINGGY, TunnelProvider.SERVEO, TunnelProvider.CLOUDFLARE_QUICK),
                http(Duration.ZERO, false)));

    assertEquals(Optional.of(TunnelProvider.CLOUDFLARE_QUICK), selection.chosen());
    assertEquals(
        "selected cloudflare-quick; skipped pinggy (unhealthy)," + " serveo (quota exhausted)",
        selection.reason());
  }

  private static void unregisteredProviderIsSkippedWithReason(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());

    ProviderSelection selection =
        fixture.select(
            "api",
            strategy(
                List.of(TunnelProvider.ZROK, TunnelProvider.PINGGY), http(Duration.ZERO, false)));

    assertEquals(Optional.of(TunnelProvider.PINGGY), selection.chosen());
    assertEquals("selected pinggy; skipped zrok (not registered)", selection.reason());
  }

  private static void excludedProviderIsSkippedWithReason(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.CLOUDFLARE_QUICK, cloudflareQuickCapabilities());
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());
    ProviderSelector selector =
        new ProviderSelector(fixture.registry, provider -> true, fixture.auditLog);
    ProviderStrategy strategy =
        strategy(
            List.of(TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY),
            http(Duration.ZERO, false));

    ProviderSelection selection =
        selector.select("api", strategy, NOW, Set.of(TunnelProvider.CLOUDFLARE_QUICK));

    assertEquals(Optional.of(TunnelProvider.PINGGY), selection.chosen());
    assertEquals("selected pinggy; skipped cloudflare-quick (failed)", selection.reason());
    assertThrows(IllegalArgumentException.class, () -> selector.select("api", strategy, NOW, null));
  }

  private static void noViableProviderLogsReason(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());

    ProviderSelection selection =
        fixture.select(
            "site", strategy(List.of(TunnelProvider.PINGGY), http(Duration.ofMinutes(30), true)));

    assertEquals(Optional.empty(), selection.chosen());
    assertEquals(List.of(), selection.viableProviders());
    AuditEntry lastAudit = fixture.audit().get(fixture.audit().size() - 1);
    assertEquals(AuditAction.SELECT_PROVIDER, lastAudit.action());
    assertEquals(selection.reason(), lastAudit.reason());
  }

  private static void selectionDecisionIsAuditedWithReason(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.register(TunnelProvider.PINGGY, pinggyCapabilities());

    ProviderSelection selection =
        fixture.select("api", strategy(List.of(TunnelProvider.PINGGY), http(Duration.ZERO, false)));

    AuditEntry expected =
        new AuditEntry(NOW, AuditAction.SELECT_PROVIDER, "api", "phone", 0L, "selected pinggy");
    assertEquals(selection.reason(), expected.reason());
    assertEquals(List.of(expected), fixture.audit());
  }

  private static void strategyJsonRoundTrips(Path databaseFile) {
    ProviderStrategy explicit =
        new ProviderStrategy(
            List.of(TunnelProvider.PINGGY, TunnelProvider.CLOUDFLARE_QUICK),
            new ProviderConstraints(
                TunnelProtocol.HTTP, Optional.of(Duration.ofMinutes(30)), true));

    assertEquals(
        "{\"prefer\":[\"pinggy\",\"cloudflare-quick\"],"
            + "\"constraints\":{\"protocol\":\"http\","
            + "\"requiredLifetimeSeconds\":1800,\"noInterstitial\":true}}",
        explicit.toJson());
    assertEquals(explicit, ProviderStrategy.fromJson(explicit.toJson()));

    ProviderStrategy auto =
        ProviderStrategy.fromJson(
            "{\"constraints\":{\"protocol\":\"tcp\",\"noInterstitial\":false}}");
    assertEquals(
        new ProviderStrategy(
            List.of(), new ProviderConstraints(TunnelProtocol.TCP, Optional.empty(), false)),
        auto);
    assertTrue(auto.isAuto(), "missing prefer list means auto");
    assertEquals(
        "{\"prefer\":[],\"constraints\":{\"protocol\":\"tcp\",\"noInterstitial\":false}}",
        auto.toJson());
  }

  private static void invalidStrategiesAndConstraintsAreRejected(Path databaseFile) {
    IllegalArgumentException autoPreference =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new ProviderStrategy(
                    List.of(TunnelProvider.AUTO),
                    new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
    assertContains("AUTO", autoPreference.getMessage());

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new ProviderStrategy(
                    List.of(TunnelProvider.PINGGY, TunnelProvider.PINGGY),
                    new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
    assertContains("duplicate", duplicate.getMessage());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ProviderStrategy(
                null, new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
    assertThrows(IllegalArgumentException.class, () -> new ProviderStrategy(List.of(), null));

    IllegalArgumentException nullProtocol =
        assertThrows(
            IllegalArgumentException.class,
            () -> new ProviderConstraints(null, Optional.empty(), false));
    assertContains("protocol", nullProtocol.getMessage());

    IllegalArgumentException nonPositiveLifetime =
        assertThrows(
            IllegalArgumentException.class,
            () -> new ProviderConstraints(TunnelProtocol.HTTP, Optional.of(Duration.ZERO), false));
    assertContains("requiredLifetime", nonPositiveLifetime.getMessage());

    assertThrows(
        IllegalArgumentException.class,
        () -> ProviderStrategy.fromJson("{\"constraints\":{\"protocol\":\"bogus\"}}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ProviderStrategy.fromJson(
                "{\"prefer\":[\"auto\"],\"constraints\":{\"protocol\":\"http\"}}"));
    assertThrows(IllegalArgumentException.class, () -> ProviderStrategy.fromJson("{}"));

    Fixture fixture = fixture(databaseFile);
    ProviderSelector selector =
        new ProviderSelector(fixture.registry, provider -> true, fixture.auditLog);
    assertThrows(IllegalArgumentException.class, () -> selector.select(" ", strategy(), NOW));
    assertThrows(IllegalArgumentException.class, () -> selector.select("api", null, NOW));
    assertThrows(IllegalArgumentException.class, () -> selector.select("api", strategy(), -1L));
  }

  private static ProviderStrategy strategy() {
    return strategy(List.of(TunnelProvider.PINGGY), http(Duration.ZERO, false));
  }

  private static ProviderStrategy strategy(
      List<TunnelProvider> preferences, ProviderConstraints constraints) {
    return new ProviderStrategy(preferences, constraints);
  }

  private static ProviderConstraints http(Duration requiredLifetime, boolean noInterstitial) {
    return new ProviderConstraints(
        TunnelProtocol.HTTP,
        requiredLifetime.isZero() ? Optional.empty() : Optional.of(requiredLifetime),
        noInterstitial);
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return new Fixture(database);
  }

  private static final class Fixture {
    private final TunnelProviderRegistry registry = new TunnelProviderRegistry();
    private final SqliteAuditDao auditLog;
    private final Map<TunnelProvider, FakeTunnelProvider> providers = new HashMap<>();
    private final Set<TunnelProvider> exhausted = new HashSet<>();

    private Fixture(SqliteCliDatabase database) {
      this.auditLog = new SqliteAuditDao(database);
    }

    private FakeTunnelProvider register(TunnelProvider id, TunnelCapabilities capabilities) {
      FakeTunnelProvider provider = new FakeTunnelProvider(id, capabilities);
      registry.register(provider);
      providers.put(id, provider);
      return provider;
    }

    private void registerFactory(TunnelProviderPluginFactory factory) {
      registry.registerFactory(factory);
    }

    private void markHealth(TunnelProvider id, EndpointHealth health) {
      providers.get(id).setHealth(health);
    }

    private void markQuotaExhausted(TunnelProvider id) {
      exhausted.add(id);
    }

    private ProviderSelection select(String service, ProviderStrategy strategy) {
      ProviderSelector selector =
          new ProviderSelector(registry, provider -> !exhausted.contains(provider), auditLog);
      return selector.select(service, strategy, NOW);
    }

    private List<AuditEntry> audit() {
      return auditLog.findAll();
    }
  }

  private static final class FakeTunnelProvider implements TunnelProviderPlugin {
    private final TunnelProvider id;
    private final TunnelCapabilities capabilities;
    private EndpointHealth health = EndpointHealth.UNKNOWN;

    FakeTunnelProvider(TunnelProvider id, TunnelCapabilities capabilities) {
      this.id = id;
      this.capabilities = capabilities;
    }

    void setHealth(EndpointHealth health) {
      this.health = health;
    }

    @Override
    public TunnelProvider id() {
      return id;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return capabilities;
    }

    @Override
    public TunnelEndpoint start(int localPort) {
      health = EndpointHealth.HEALTHY;
      return new TunnelEndpoint(
          id, "https://" + id.wireValue() + ".example", Optional.of(EXPIRES_AT));
    }

    @Override
    public EndpointHealth health() {
      return health;
    }

    @Override
    public void stop() {
      health = EndpointHealth.UNKNOWN;
    }
  }

  private static TunnelCapabilities cloudflareQuickCapabilities() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP),
        AddressShape.PUBLIC_URL,
        Optional.empty(),
        false,
        false,
        Set.of(TunnelAuth.NONE),
        RunnerRequirement.embedded(),
        "no account, random trycloudflare.com name");
  }

  private static TunnelCapabilities pinggyCapabilities() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP, TunnelProtocol.TCP),
        AddressShape.PUBLIC_URL,
        Optional.of(Duration.ofMinutes(60)),
        true,
        true,
        Set.of(TunnelAuth.SSH_KEY),
        RunnerRequirement.ssh(),
        "60 min free, browser screening page");
  }

  private static TunnelCapabilities httpOnlyPinggy() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP),
        AddressShape.PUBLIC_URL,
        Optional.of(Duration.ofMinutes(60)),
        true,
        true,
        Set.of(TunnelAuth.SSH_KEY),
        RunnerRequirement.ssh(),
        "60 min free, browser screening page");
  }

  private static TunnelCapabilities tcpOnlyPinggy() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.TCP),
        AddressShape.PUBLIC_URL,
        Optional.of(Duration.ofMinutes(60)),
        true,
        true,
        Set.of(TunnelAuth.SSH_KEY),
        RunnerRequirement.ssh(),
        "60 min free, browser screening page");
  }

  private static TunnelCapabilities boreCapabilities() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.TCP),
        AddressShape.HOST_PORT,
        Optional.empty(),
        false,
        false,
        Set.of(TunnelAuth.NONE),
        RunnerRequirement.binary("bore"),
        "no expiry");
  }

  private static TunnelCapabilities serveoCapabilities() {
    return new TunnelCapabilities(
        EnumSet.of(TunnelProtocol.HTTP),
        AddressShape.PUBLIC_URL,
        Optional.of(Duration.ofMinutes(10)),
        true,
        false,
        Set.of(TunnelAuth.SSH_KEY),
        RunnerRequirement.ssh(),
        "anonymous 10 min");
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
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
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
