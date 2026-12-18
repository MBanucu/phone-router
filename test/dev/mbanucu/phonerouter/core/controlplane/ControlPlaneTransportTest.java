package dev.mbanucu.phonerouter.core.controlplane;

import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for the ControlPlaneTransport SPI, built-ins, strategy, selector and status API. */
public final class ControlPlaneTransportTest {

  public static void main(String[] args) throws Exception {
    registryListsFourBuiltInTransportsAndCapabilityTable();
    registryRejectsInvalidAndDuplicateTransports();
    strategyDefaultsToFallbackChainAndRoundTripsJson();
    strategyRejectsEmptyDuplicateAndUnknownTransports();
    selectorPicksConfiguredAndFallsBackFailClosed();
    capabilitiesAndRequestsValidateAndFilter();
    builtInsReportStatusWithoutStartingTunnels();
    statusEndpointReportsSelectionAndFailsClosed();
    System.out.println("PASS ControlPlaneTransportTest");
  }

  private static void registryListsFourBuiltInTransportsAndCapabilityTable() {
    ControlPlaneTransportRegistry registry = BuiltInControlPlaneTransports.registry();

    assertEquals(
        List.of(
            ControlPlaneTransportKind.CLOUDFLARE_QUICK,
            ControlPlaneTransportKind.DIRECT_LAN,
            ControlPlaneTransportKind.NGROK,
            ControlPlaneTransportKind.TAILSCALE_SERVE),
        registry.transports().stream().map(ControlPlaneTransport::kind).toList());
    assertEquals(
        Optional.of(registry.require(ControlPlaneTransportKind.NGROK)),
        registry.find(ControlPlaneTransportKind.NGROK));
    assertContains(
        assertThrows(
                IllegalArgumentException.class,
                () -> BuiltInControlPlaneTransports.registry().require(null))
            .getMessage(),
        "kind");

    String expected =
        String.join(
            "\n",
            "| Transport | Reachability | Stable | Account | DNS TXT | Description |",
            "| --- | --- | --- | --- | --- | --- |",
            "| cloudflare-quick | internet | no | no | yes | cloudflared quick tunnel; random"
                + " trycloudflare.com address published via DNS TXT |",
            "| direct-lan | lan | no | no | no | LAN directory listeners on private"
                + " hotspot/Wi-Fi/USB addresses |",
            "| ngrok | internet | yes | yes | no | external ngrok agent forwarding the configured"
                + " base URL (scripts/ngrok-agent.sh) |",
            "| tailscale-serve | tailnet | yes | yes | no | tailscale serve over the tailnet with"
                + " a stable ts.net address |");
    assertEquals(expected, registry.capabilityTable());
  }

  private static void registryRejectsInvalidAndDuplicateTransports() {
    ControlPlaneTransportRegistry registry = new ControlPlaneTransportRegistry();
    FakeTransport ngrok =
        new FakeTransport(ControlPlaneTransportKind.NGROK, internetCapabilities());
    registry.register(ngrok);

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                registry.register(
                    new FakeTransport(ControlPlaneTransportKind.NGROK, internetCapabilities())));
    assertContains(duplicate.getMessage(), "already registered");

    assertThrows(IllegalArgumentException.class, () -> registry.register(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeTransport(null, internetCapabilities())));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeTransport(ControlPlaneTransportKind.DIRECT_LAN, null)));
    assertThrows(IllegalArgumentException.class, () -> registry.find(null));
    assertEquals(Optional.empty(), registry.find(ControlPlaneTransportKind.DIRECT_LAN));
  }

  private static void strategyDefaultsToFallbackChainAndRoundTripsJson() {
    ControlPlaneTransportStrategy defaults = ControlPlaneTransportStrategy.defaults();

    assertEquals(
        List.of(
            ControlPlaneTransportKind.NGROK,
            ControlPlaneTransportKind.CLOUDFLARE_QUICK,
            ControlPlaneTransportKind.TAILSCALE_SERVE,
            ControlPlaneTransportKind.DIRECT_LAN),
        defaults.transports());
    assertEquals(
        "{\"transports\":[\"ngrok\",\"cloudflare-quick\",\"tailscale-serve\",\"direct-lan\"]}",
        defaults.toJson());
    assertEquals(defaults, ControlPlaneTransportStrategy.fromJson(defaults.toJson()));

    ControlPlaneTransportStrategy configured =
        ControlPlaneTransportStrategy.fromJson(
            "{\"transports\":[\"tailscale-serve\",\"direct-lan\"]}");
    assertEquals(
        List.of(ControlPlaneTransportKind.TAILSCALE_SERVE, ControlPlaneTransportKind.DIRECT_LAN),
        configured.transports());
    assertEquals("{\"transports\":[\"tailscale-serve\",\"direct-lan\"]}", configured.toJson());
    assertEquals(
        List.of(ControlPlaneTransportKind.CLOUDFLARE_QUICK, ControlPlaneTransportKind.NGROK),
        ControlPlaneTransportStrategy.fromWireValues(List.of("cloudflare-quick", "ngrok"))
            .transports());
  }

  private static void strategyRejectsEmptyDuplicateAndUnknownTransports() {
    IllegalArgumentException empty =
        assertThrows(
            IllegalArgumentException.class, () -> new ControlPlaneTransportStrategy(List.of()));
    assertContains(empty.getMessage(), "transports");

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new ControlPlaneTransportStrategy(
                    List.of(ControlPlaneTransportKind.NGROK, ControlPlaneTransportKind.NGROK)));
    assertContains(duplicate.getMessage(), "duplicate");

    assertThrows(
        IllegalArgumentException.class,
        () -> ControlPlaneTransportStrategy.fromJson("{\"transports\":[\"bogus\"]}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ControlPlaneTransportStrategy.fromJson("{\"transports\":[]}"));
    assertThrows(
        IllegalArgumentException.class, () -> ControlPlaneTransportStrategy.fromWireValues(null));
    assertThrows(IllegalArgumentException.class, () -> ControlPlaneTransportKind.fromWire(null));
    assertThrows(
        IllegalArgumentException.class, () -> ControlPlaneTransportKind.fromWire("carrier-pigeon"));
  }

  private static void selectorPicksConfiguredAndFallsBackFailClosed() {
    ControlPlaneTransportRegistry registry = BuiltInControlPlaneTransports.registry();
    ControlPlaneTransportSelector selector = new ControlPlaneTransportSelector(registry);

    ControlPlaneTransportSelection primary =
        selector.select(
            ControlPlaneTransportStrategy.defaults(), ControlPlaneTransportRequest.standard());
    assertEquals(
        Optional.of(ControlPlaneTransportKind.NGROK),
        primary.chosen().map(ControlPlaneTransport::kind));
    assertEquals("selected ngrok", primary.reason());

    ControlPlaneTransportSelection configured =
        selector.select(
            ControlPlaneTransportStrategy.fromJson(
                "{\"transports\":[\"cloudflare-quick\",\"ngrok\"]}"),
            ControlPlaneTransportRequest.standard());
    assertEquals(
        Optional.of(ControlPlaneTransportKind.CLOUDFLARE_QUICK),
        configured.chosen().map(ControlPlaneTransport::kind));
    assertEquals("selected cloudflare-quick", configured.reason());

    ControlPlaneTransportSelection unavailable =
        selector.select(
            new ControlPlaneTransportStrategy(
                List.of(
                    ControlPlaneTransportKind.CLOUDFLARE_QUICK,
                    ControlPlaneTransportKind.TAILSCALE_SERVE)),
            ControlPlaneTransportRequest.standard(),
            Set.of(ControlPlaneTransportKind.TAILSCALE_SERVE));
    assertEquals(
        Optional.of(ControlPlaneTransportKind.TAILSCALE_SERVE),
        unavailable.chosen().map(ControlPlaneTransport::kind));
    assertEquals(
        "selected tailscale-serve; skipped cloudflare-quick (unavailable)", unavailable.reason());

    ControlPlaneTransportSelection stablePublic =
        selector.select(
            new ControlPlaneTransportStrategy(
                List.of(
                    ControlPlaneTransportKind.CLOUDFLARE_QUICK, ControlPlaneTransportKind.NGROK)),
            ControlPlaneTransportRequest.stablePublic());
    assertEquals(
        Optional.of(ControlPlaneTransportKind.NGROK),
        stablePublic.chosen().map(ControlPlaneTransport::kind));
    assertEquals(
        "selected ngrok; skipped cloudflare-quick (address not stable)", stablePublic.reason());

    ControlPlaneTransportSelection publicOnly =
        selector.select(
            new ControlPlaneTransportStrategy(
                List.of(
                    ControlPlaneTransportKind.TAILSCALE_SERVE,
                    ControlPlaneTransportKind.DIRECT_LAN,
                    ControlPlaneTransportKind.CLOUDFLARE_QUICK)),
            ControlPlaneTransportRequest.publicReachable());
    assertEquals(
        Optional.of(ControlPlaneTransportKind.CLOUDFLARE_QUICK),
        publicOnly.chosen().map(ControlPlaneTransport::kind));
    assertEquals(
        "selected cloudflare-quick; skipped tailscale-serve (not internet reachable),"
            + " direct-lan (not internet reachable)",
        publicOnly.reason());

    ControlPlaneTransportSelection none =
        selector.select(
            new ControlPlaneTransportStrategy(List.of(ControlPlaneTransportKind.NGROK)),
            ControlPlaneTransportRequest.standard(),
            Set.of());
    assertTrue(none.chosen().isEmpty(), "no available transport must fail closed");
    assertEquals("no viable transport; skipped ngrok (unavailable)", none.reason());

    ControlPlaneTransportSelection missing =
        new ControlPlaneTransportSelector(new ControlPlaneTransportRegistry())
            .select(
                ControlPlaneTransportStrategy.defaults(), ControlPlaneTransportRequest.standard());
    assertTrue(missing.chosen().isEmpty(), "empty registry must fail closed");
    assertContains(missing.reason(), "ngrok (not registered)");

    ControlPlaneTransportRegistry fallbacks = new ControlPlaneTransportRegistry();
    fallbacks.register(
        new FakeTransport(
            ControlPlaneTransportKind.NGROK,
            internetCapabilities(),
            ControlPlaneTransportStatus.unhealthy("quota exhausted")));
    fallbacks.register(
        new FakeTransport(
            ControlPlaneTransportKind.CLOUDFLARE_QUICK,
            internetCapabilities(),
            ControlPlaneTransportStatus.healthy("running")));
    ControlPlaneTransportSelection skippedUnhealthy =
        new ControlPlaneTransportSelector(fallbacks)
            .select(
                new ControlPlaneTransportStrategy(
                    List.of(
                        ControlPlaneTransportKind.NGROK,
                        ControlPlaneTransportKind.CLOUDFLARE_QUICK)),
                ControlPlaneTransportRequest.standard());
    assertEquals(
        Optional.of(ControlPlaneTransportKind.CLOUDFLARE_QUICK),
        skippedUnhealthy.chosen().map(ControlPlaneTransport::kind));
    assertEquals(
        "selected cloudflare-quick; skipped ngrok (unhealthy: quota exhausted)",
        skippedUnhealthy.reason());

    ControlPlaneTransportRegistry throwing = new ControlPlaneTransportRegistry();
    throwing.register(
        new FakeTransport(ControlPlaneTransportKind.NGROK, internetCapabilities()) {
          @Override
          public ControlPlaneTransportStatus status() {
            throw new IllegalStateException("status boom");
          }
        });
    throwing.register(
        new FakeTransport(
            ControlPlaneTransportKind.CLOUDFLARE_QUICK,
            internetCapabilities(),
            ControlPlaneTransportStatus.unknown("starting")));
    ControlPlaneTransportSelection statusError =
        new ControlPlaneTransportSelector(throwing)
            .select(
                new ControlPlaneTransportStrategy(
                    List.of(
                        ControlPlaneTransportKind.NGROK,
                        ControlPlaneTransportKind.CLOUDFLARE_QUICK)),
                ControlPlaneTransportRequest.standard());
    assertEquals(
        Optional.of(ControlPlaneTransportKind.CLOUDFLARE_QUICK),
        statusError.chosen().map(ControlPlaneTransport::kind));
    assertEquals(
        "selected cloudflare-quick; skipped ngrok (status error: status boom)",
        statusError.reason());

    ControlPlaneTransportRegistry rejecting = new ControlPlaneTransportRegistry();
    rejecting.register(
        new FakeTransport(ControlPlaneTransportKind.NGROK, internetCapabilities()) {
          @Override
          public Optional<String> rejection(ControlPlaneTransportRequest request) {
            throw new IllegalArgumentException("reject boom");
          }
        });
    ControlPlaneTransportSelection rejectionError =
        new ControlPlaneTransportSelector(rejecting)
            .select(
                new ControlPlaneTransportStrategy(List.of(ControlPlaneTransportKind.NGROK)),
                ControlPlaneTransportRequest.standard());
    assertTrue(rejectionError.chosen().isEmpty(), "throwing plugin must fail closed");
    assertEquals(
        "no viable transport; skipped ngrok (rejection error: reject boom)",
        rejectionError.reason());

    ControlPlaneTransportRegistry nullStatus = new ControlPlaneTransportRegistry();
    nullStatus.register(
        new FakeTransport(ControlPlaneTransportKind.NGROK, internetCapabilities(), null));
    ControlPlaneTransportSelection nullStatusResult =
        new ControlPlaneTransportSelector(nullStatus)
            .select(
                new ControlPlaneTransportStrategy(List.of(ControlPlaneTransportKind.NGROK)),
                ControlPlaneTransportRequest.standard());
    assertTrue(nullStatusResult.chosen().isEmpty(), "null status must fail closed");
    assertContains(nullStatusResult.reason(), "status error");

    assertThrows(IllegalArgumentException.class, () -> new ControlPlaneTransportSelector(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> selector.select(null, ControlPlaneTransportRequest.standard()));
    assertThrows(
        IllegalArgumentException.class,
        () -> selector.select(ControlPlaneTransportStrategy.defaults(), null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            selector.select(
                ControlPlaneTransportStrategy.defaults(),
                ControlPlaneTransportRequest.standard(),
                null));
  }

  private static void capabilitiesAndRequestsValidateAndFilter() {
    ControlPlaneTransportCapabilities capabilities =
        new ControlPlaneTransportCapabilities(
            ControlPlaneReachability.INTERNET, true, true, false, "desc");
    assertEquals(ControlPlaneReachability.INTERNET, capabilities.reachability());
    assertThrows(
        IllegalArgumentException.class,
        () -> new ControlPlaneTransportCapabilities(null, true, true, false, "desc"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ControlPlaneTransportCapabilities(
                ControlPlaneReachability.LAN, true, true, false, " "));

    assertEquals(
        ControlPlaneTransportRequest.standard(), new ControlPlaneTransportRequest(false, false));
    assertTrue(!ControlPlaneTransportRequest.standard().requirePublic(), "standard public");
    assertTrue(!ControlPlaneTransportRequest.standard().requireStableAddress(), "standard stable");
    assertTrue(ControlPlaneTransportRequest.publicReachable().requirePublic(), "public");
    assertTrue(ControlPlaneTransportRequest.stablePublic().requireStableAddress(), "stable public");

    assertThrows(
        IllegalArgumentException.class, () -> new ControlPlaneTransportStatus(null, "detail"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ControlPlaneTransportStatus(EndpointHealth.HEALTHY, " "));
    assertEquals(
        new ControlPlaneTransportStatus(EndpointHealth.HEALTHY, "ready"),
        ControlPlaneTransportStatus.healthy(" ready "));
    assertEquals(
        new ControlPlaneTransportStatus(EndpointHealth.UNHEALTHY, "down"),
        ControlPlaneTransportStatus.unhealthy("down"));
    assertEquals(
        new ControlPlaneTransportStatus(EndpointHealth.UNKNOWN, "not started"),
        ControlPlaneTransportStatus.unknown("not started"));

    FakeTransport publicTransport =
        new FakeTransport(ControlPlaneTransportKind.NGROK, capabilities);
    assertTrue(
        publicTransport.rejection(ControlPlaneTransportRequest.standard()).isEmpty(),
        "standard request accepts internet transport");
    assertThrows(IllegalArgumentException.class, () -> publicTransport.rejection(null));
  }

  private static void builtInsReportStatusWithoutStartingTunnels() {
    ControlPlaneTransportRegistry registry = BuiltInControlPlaneTransports.registry();
    for (ControlPlaneTransport transport : registry.transports()) {
      assertEquals(
          EndpointHealth.UNKNOWN,
          transport.status().health(),
          transport.kind().wireValue() + " default built-in is not started");
    }
    assertContains(
        registry.require(ControlPlaneTransportKind.NGROK).status().detail(), "ngrok-agent.sh");
    assertContains(
        registry.require(ControlPlaneTransportKind.CLOUDFLARE_QUICK).status().detail(),
        "not started");
    assertContains(
        registry.require(ControlPlaneTransportKind.TAILSCALE_SERVE).status().detail(),
        "not started");
    assertContains(
        registry.require(ControlPlaneTransportKind.DIRECT_LAN).status().detail(),
        "LanDirectoryServer");

    AtomicInteger starts = new AtomicInteger();
    TunnelProviderPlugin healthyCloudflare =
        new FakeRunner(TunnelProvider.CLOUDFLARE_QUICK, EndpointHealth.HEALTHY, starts);
    CloudflareQuickControlPlaneTransport cloudflare =
        new CloudflareQuickControlPlaneTransport(healthyCloudflare);
    assertEquals(EndpointHealth.HEALTHY, cloudflare.status().health());
    assertContains(cloudflare.status().detail(), "cloudflared");
    assertEquals(0, starts.get());

    TunnelProviderPlugin unhealthyTailscale =
        new FakeRunner(TunnelProvider.TAILSCALE_SERVE, EndpointHealth.UNHEALTHY, starts);
    TailscaleServeControlPlaneTransport tailscale =
        new TailscaleServeControlPlaneTransport(unhealthyTailscale);
    assertEquals(EndpointHealth.UNHEALTHY, tailscale.status().health());
    assertContains(tailscale.status().detail(), "tailscale");
    assertEquals(0, starts.get());

    NgrokControlPlaneTransport ngrok =
        new NgrokControlPlaneTransport(
            () -> ControlPlaneTransportStatus.healthy("agent script configured"));
    assertEquals(EndpointHealth.HEALTHY, ngrok.status().health());
    assertContains(ngrok.status().detail(), "agent script");

    DirectLanControlPlaneTransport directLan =
        new DirectLanControlPlaneTransport(
            () -> ControlPlaneTransportStatus.healthy("listening on 1 private address"));
    assertEquals(
        ControlPlaneTransportStatus.healthy("listening on 1 private address"), directLan.status());

    DirectLanControlPlaneTransport brokenDirectLan = new DirectLanControlPlaneTransport(() -> null);
    assertThrows(IllegalStateException.class, brokenDirectLan::status);
    assertThrows(
        IllegalArgumentException.class, () -> BuiltInControlPlaneTransports.registry(null));
    assertThrows(IllegalArgumentException.class, () -> new NgrokControlPlaneTransport(null));
    assertThrows(
        IllegalArgumentException.class, () -> new CloudflareQuickControlPlaneTransport(null));
    assertThrows(
        IllegalArgumentException.class, () -> new TailscaleServeControlPlaneTransport(null));
    assertThrows(IllegalArgumentException.class, () -> new DirectLanControlPlaneTransport(null));
  }

  private static void statusEndpointReportsSelectionAndFailsClosed() {
    ControlPlaneTransportRegistry registry =
        BuiltInControlPlaneTransports.registry(
            () -> ControlPlaneTransportStatus.unhealthy("no LAN listeners bound"));
    ControlPlaneStatusEndpoint endpoint =
        new ControlPlaneStatusEndpoint(registry, ControlPlaneTransportStrategy.defaults());

    Response ok = endpoint.handle(request("GET", "/_admin/control-plane"));
    assertEquals(200, ok.status());
    assertEquals("application/json; charset=utf-8", ok.headers().get("Content-Type"));
    JsonObject body = JsonObject.parse(new String(ok.body(), StandardCharsets.UTF_8));
    assertEquals(
        List.of("ngrok", "cloudflare-quick", "tailscale-serve", "direct-lan"),
        body.requireStringList("strategy"));
    assertEquals(Optional.of("ngrok"), body.optionalString("selected"));
    assertEquals(
        "selected ngrok; skipped direct-lan (unhealthy: no LAN listeners bound)",
        body.requireString("reason"));
    List<JsonObject> transports = body.requireObjectList("transports");
    assertEquals(4, transports.size());
    assertEquals("cloudflare-quick", transports.get(0).requireString("kind"));
    assertEquals("internet", transports.get(0).requireString("reachability"));
    assertEquals(Boolean.FALSE, transports.get(0).optionalBoolean("stableAddress").orElseThrow());
    assertEquals(
        Boolean.TRUE, transports.get(0).optionalBoolean("dnsPointerRequired").orElseThrow());
    assertEquals("unknown", transports.get(0).requireString("health"));
    assertEquals("direct-lan", transports.get(1).requireString("kind"));
    assertEquals("unhealthy", transports.get(1).requireString("health"));
    assertContains(transports.get(1).requireString("detail"), "no LAN listeners");

    ControlPlaneTransportRegistry failing = new ControlPlaneTransportRegistry();
    failing.register(
        new FakeTransport(ControlPlaneTransportKind.NGROK, internetCapabilities()) {
          @Override
          public ControlPlaneTransportStatus status() {
            throw new IllegalStateException("boom");
          }
        });
    ControlPlaneStatusEndpoint failed =
        new ControlPlaneStatusEndpoint(
            failing, new ControlPlaneTransportStrategy(List.of(ControlPlaneTransportKind.NGROK)));
    Response failedResponse = failed.handle(request("GET", "/_admin/control-plane"));
    assertEquals(200, failedResponse.status());
    JsonObject failedBody =
        JsonObject.parse(new String(failedResponse.body(), StandardCharsets.UTF_8));
    assertTrue(failedBody.optionalString("selected").isEmpty(), "throwing status fails closed");
    assertContains(failedBody.requireString("reason"), "status error: boom");
    JsonObject failedTransport = failedBody.requireObjectList("transports").get(0);
    assertEquals("unhealthy", failedTransport.requireString("health"));
    assertContains(failedTransport.requireString("detail"), "status error: boom");

    Response wrongPath = endpoint.handle(request("GET", "/_admin/other"));
    assertEquals(404, wrongPath.status());
    Response wrongMethod = endpoint.handle(request("POST", "/_admin/control-plane"));
    assertEquals(405, wrongMethod.status());
    assertEquals("GET", wrongMethod.headers().get("Allow"));

    assertThrows(
        IllegalArgumentException.class,
        () -> new ControlPlaneStatusEndpoint(null, ControlPlaneTransportStrategy.defaults()));
    assertThrows(
        IllegalArgumentException.class, () -> new ControlPlaneStatusEndpoint(registry, null));
  }

  private static Request request(String method, String target) {
    return new Request(method, target, Map.of(), new byte[0]);
  }

  private static ControlPlaneTransportCapabilities internetCapabilities() {
    return new ControlPlaneTransportCapabilities(
        ControlPlaneReachability.INTERNET, true, true, false, "internet");
  }

  private static class FakeTransport implements ControlPlaneTransport {
    private final ControlPlaneTransportKind kind;
    private final ControlPlaneTransportCapabilities capabilities;
    private final ControlPlaneTransportStatus status;

    FakeTransport(ControlPlaneTransportKind kind, ControlPlaneTransportCapabilities capabilities) {
      this(kind, capabilities, ControlPlaneTransportStatus.unknown("not started"));
    }

    FakeTransport(
        ControlPlaneTransportKind kind,
        ControlPlaneTransportCapabilities capabilities,
        ControlPlaneTransportStatus status) {
      this.kind = kind;
      this.capabilities = capabilities;
      this.status = status;
    }

    @Override
    public ControlPlaneTransportKind kind() {
      return kind;
    }

    @Override
    public ControlPlaneTransportCapabilities capabilities() {
      return capabilities;
    }

    @Override
    public ControlPlaneTransportStatus status() {
      return status;
    }
  }

  private static final class FakeRunner implements TunnelProviderPlugin {
    private final TunnelProvider id;
    private final EndpointHealth health;
    private final AtomicInteger starts;

    FakeRunner(TunnelProvider id, EndpointHealth health, AtomicInteger starts) {
      this.id = id;
      this.health = health;
      this.starts = starts;
    }

    @Override
    public TunnelProvider id() {
      return id;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP),
          AddressShape.PUBLIC_URL,
          Optional.empty(),
          false,
          false,
          Set.of(TunnelAuth.NONE),
          RunnerRequirement.binary("fake"),
          "fake runner");
    }

    @Override
    public TunnelEndpoint start(int localPort) {
      starts.incrementAndGet();
      throw new AssertionError("control plane tests must never start a tunnel");
    }

    @Override
    public EndpointHealth health() {
      return health;
    }

    @Override
    public void stop() {}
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

  private static void assertContains(String actual, String expectedPart) {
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

  private static void assertEquals(Object expected, Object actual, String message) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError(message + ": expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
