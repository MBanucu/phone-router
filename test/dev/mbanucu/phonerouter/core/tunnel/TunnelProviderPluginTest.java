package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** JVM tests for the tunnel-provider plugin SPI, registry and capability table. */
public final class TunnelProviderPluginTest {
  private static final long EXPIRES_AT = 1_700_000_300_000L;

  public static void main(String[] args) {
    fakeProviderImplementsStartHealthStop();
    registryResolvesProvidersById();
    registryFactoryCreatesFreshPluginPerTunnel();
    registryRejectsDuplicateAndAutoProviders();
    registryGeneratesCapabilityTableFromDescriptors();
    invalidDescriptorsAndEndpointsAreRejected();
    System.out.println("PASS TunnelProviderPluginTest");
  }

  private static void fakeProviderImplementsStartHealthStop() {
    FakeTunnelProvider provider =
        new FakeTunnelProvider(TunnelProvider.PINGGY, pinggyCapabilities());

    assertEquals(EndpointHealth.UNKNOWN, provider.health());
    assertTrue(!provider.stopped, "fresh provider is not stopped");

    TunnelEndpoint endpoint = provider.start(8080);

    assertEquals(8080, provider.startedPort);
    assertEquals(
        new TunnelEndpoint(
            TunnelProvider.PINGGY, "https://pinggy.example", Optional.of(EXPIRES_AT)),
        endpoint);
    assertEquals(EndpointHealth.HEALTHY, provider.health());
    assertTrue(pinggyCapabilities().supportsProtocol(TunnelProtocol.HTTP), "http supported");
    assertTrue(!pinggyCapabilities().supportsProtocol(TunnelProtocol.UDP), "udp unsupported");

    provider.stop();

    assertTrue(provider.stopped, "stop releases the tunnel");
    assertEquals(EndpointHealth.UNKNOWN, provider.health());
  }

  private static void registryResolvesProvidersById() {
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    FakeTunnelProvider pinggy = new FakeTunnelProvider(TunnelProvider.PINGGY, pinggyCapabilities());
    registry.register(pinggy);

    assertEquals(Optional.of(pinggy), registry.find(TunnelProvider.PINGGY));
    assertEquals(pinggy, registry.require(TunnelProvider.PINGGY));
    assertEquals(Optional.empty(), registry.find(TunnelProvider.BORE));
    IllegalArgumentException error =
        assertThrows(IllegalArgumentException.class, () -> registry.require(TunnelProvider.BORE));
    assertContains("bore", error.getMessage());
  }

  private static void registryFactoryCreatesFreshPluginPerTunnel() {
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    java.util.concurrent.atomic.AtomicInteger created =
        new java.util.concurrent.atomic.AtomicInteger();
    registry.registerFactory(() -> {
      created.incrementAndGet();
      return new FakeTunnelProvider(TunnelProvider.BORE, boreCapabilities());
    });

    TunnelProviderPlugin first = registry.create(TunnelProvider.BORE);
    TunnelProviderPlugin second = registry.create(TunnelProvider.BORE);

    assertTrue(created.get() >= 3, "factory creates a prototype and one plugin per tunnel");
    assertTrue(first != second, "factory must create a fresh plugin per tunnel");
    assertEquals(TunnelProvider.BORE, first.id());
    assertEquals(
        Optional.of(TunnelProvider.BORE),
        registry.find(TunnelProvider.BORE).map(TunnelProviderPlugin::id));
    IllegalArgumentException unknown =
        assertThrows(IllegalArgumentException.class, () -> registry.create(TunnelProvider.PINGGY));
    assertContains("pinggy", unknown.getMessage());
    assertThrows(IllegalArgumentException.class, () -> registry.registerFactory(null));
  }

  private static void registryRejectsDuplicateAndAutoProviders() {
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    registry.register(new FakeTunnelProvider(TunnelProvider.BORE, boreCapabilities()));

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                registry.register(new FakeTunnelProvider(TunnelProvider.BORE, boreCapabilities())));
    assertContains("already registered", duplicate.getMessage());

    IllegalArgumentException auto =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                registry.register(new FakeTunnelProvider(TunnelProvider.AUTO, boreCapabilities())));
    assertContains("AUTO", auto.getMessage());

    assertThrows(IllegalArgumentException.class, () -> registry.register(null));
    assertThrows(IllegalArgumentException.class, () -> registry.find(TunnelProvider.AUTO));
    assertThrows(IllegalArgumentException.class, () -> registry.find(null));
  }

  private static void registryGeneratesCapabilityTableFromDescriptors() {
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    FakeTunnelProvider pinggy = new FakeTunnelProvider(TunnelProvider.PINGGY, pinggyCapabilities());
    FakeTunnelProvider bore = new FakeTunnelProvider(TunnelProvider.BORE, boreCapabilities());
    registry.register(pinggy);
    registry.register(bore);

    assertEquals(List.of(bore, pinggy), registry.providers());
    String expected =
        String.join(
            "\n",
            "| Provider | Protocols | Address | Lifetime | Expiry known | Interstitial | Auth"
                + " | Runner | Quota notes |",
            "| --- | --- | --- | --- | --- | --- | --- | --- | --- |",
            "| bore | tcp | host-port | none | no | no | none | binary:bore | no expiry |",
            "| pinggy | http, tcp | public-url | PT1H | yes | yes | ssh-key | ssh |"
                + " 60 min free, screening page |");
    assertEquals(expected, registry.capabilityTable());
  }

  private static void invalidDescriptorsAndEndpointsAreRejected() {
    IllegalArgumentException noProtocols =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new TunnelCapabilities(
                    Set.of(),
                    AddressShape.PUBLIC_URL,
                    Optional.empty(),
                    false,
                    false,
                    Set.of(TunnelAuth.NONE),
                    RunnerRequirement.embedded(),
                    "notes"));
    assertContains("protocols", noProtocols.getMessage());

    IllegalArgumentException expiryWithoutLifetime =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new TunnelCapabilities(
                    Set.of(TunnelProtocol.HTTP),
                    AddressShape.PUBLIC_URL,
                    Optional.empty(),
                    true,
                    false,
                    Set.of(TunnelAuth.NONE),
                    RunnerRequirement.embedded(),
                    "notes"));
    assertContains("expiryKnown", expiryWithoutLifetime.getMessage());

    IllegalArgumentException zeroLifetime =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new TunnelCapabilities(
                    Set.of(TunnelProtocol.HTTP),
                    AddressShape.PUBLIC_URL,
                    Optional.of(Duration.ZERO),
                    false,
                    false,
                    Set.of(TunnelAuth.NONE),
                    RunnerRequirement.embedded(),
                    "notes"));
    assertContains("lifetime", zeroLifetime.getMessage());

    IllegalArgumentException emptyAuth =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new TunnelCapabilities(
                    Set.of(TunnelProtocol.HTTP),
                    AddressShape.PUBLIC_URL,
                    Optional.empty(),
                    false,
                    false,
                    Set.of(),
                    RunnerRequirement.embedded(),
                    "notes"));
    assertContains("authModes", emptyAuth.getMessage());

    IllegalArgumentException blankNotes =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new TunnelCapabilities(
                    Set.of(TunnelProtocol.HTTP),
                    AddressShape.PUBLIC_URL,
                    Optional.empty(),
                    false,
                    false,
                    Set.of(TunnelAuth.NONE),
                    RunnerRequirement.embedded(),
                    " "));
    assertContains("quotaNotes", blankNotes.getMessage());

    IllegalArgumentException blankBinary =
        assertThrows(IllegalArgumentException.class, () -> RunnerRequirement.binary(" "));
    assertContains("command", blankBinary.getMessage());

    IllegalArgumentException autoEndpoint =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new TunnelEndpoint(TunnelProvider.AUTO, "https://auto.example", Optional.empty()));
    assertContains("AUTO", autoEndpoint.getMessage());

    IllegalArgumentException blankAddress =
        assertThrows(
            IllegalArgumentException.class,
            () -> new TunnelEndpoint(TunnelProvider.PINGGY, " ", Optional.empty()));
    assertContains("address", blankAddress.getMessage());

    IllegalArgumentException nonPositiveExpiry =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new TunnelEndpoint(
                    TunnelProvider.PINGGY, "https://pinggy.example", Optional.of(0L)));
    assertContains("expiresAt", nonPositiveExpiry.getMessage());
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
        "60 min free, screening page");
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

  private static final class FakeTunnelProvider implements TunnelProviderPlugin {
    private final TunnelProvider id;
    private final TunnelCapabilities capabilities;
    private final String address;
    private final Optional<Long> expiresAt;
    private EndpointHealth health = EndpointHealth.UNKNOWN;
    private int startedPort;
    private boolean stopped;

    FakeTunnelProvider(TunnelProvider id, TunnelCapabilities capabilities) {
      this.id = id;
      this.capabilities = capabilities;
      this.address = "https://" + id.wireValue() + ".example";
      this.expiresAt = Optional.of(EXPIRES_AT);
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
      startedPort = localPort;
      health = EndpointHealth.HEALTHY;
      return new TunnelEndpoint(id, address, expiresAt);
    }

    @Override
    public EndpointHealth health() {
      return health;
    }

    @Override
    public void stop() {
      stopped = true;
      health = EndpointHealth.UNKNOWN;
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
