package dev.mbanucu.phonerouter.core.registry;

import java.util.List;
import java.util.Optional;

/** JVM tests for registry data classes and their JSON serialization. */
public final class RegistryModelsTest {
  private static final String ROUTE_JSON =
      "{\"name\":\"herdr\",\"provider\":\"nixos\",\"protocol\":\"website\","
          + "\"publicPath\":\"/herdr\",\"upstream\":\"http://127.0.0.1:7681\","
          + "\"auth\":\"gateway-login\",\"status\":\"active\","
          + "\"tunnelProvider\":\"cloudflare-quick\",\"resolution\":\"redirect\","
          + "\"tunnelOwner\":\"supervised\",\"updateMode\":\"push-pull\","
          + "\"handoverMode\":\"ack-barrier\",\"shortcutMode\":\"auto\",\"notes\":\"via ttyd\"}";
  private static final String ENDPOINT_JSON =
      "{\"service\":\"herdr\",\"gadget\":\"nixos-laptop\",\"provider\":\"cloudflare-quick\","
          + "\"tunnelOwner\":\"service\",\"endpoint\":\"https://x.trycloudflare.com\","
          + "\"generation\":3,\"issuedAt\":1766000000000,\"expiresAt\":1766003600000,"
          + "\"health\":\"healthy\",\"leaseExpiresAt\":1766001800000,"
          + "\"fallback\":\"https://old.trycloudflare.com\","
          + "\"candidates\":[{\"kind\":\"loopback\",\"address\":\"127.0.0.1:7681\","
          + "\"ttl\":30,\"expiresAt\":1766000030000}]}";

  public static void main(String[] args) {
    routeRoundTripsJson();
    routeRejectsPublicPathWithoutSlash();
    routeRejectsInvalidPublicPathSegments();
    candidateRoundTripsJson();
    candidateRejectsUnsafeAddresses();
    endpointRoundTripsJson();
    endpointExpiryHonorsLeaseAndLifetimeDeadlines();
    endpointOmitsAbsentFallback();
    endpointRejectsUnsafeAddresses();
    gadgetRoundTripsJson();
    gadgetOmitsAbsentTokenHash();
    gadgetJsonOmitsTokenHash();
    gadgetSummaryCarriesMaskedIdAndOriginDefaults();
    enumsUseSchemaWireValues();
    shortcutModesGateTunnelAndLocalExposure();
    jsonRejectsUnknownEnumValue();
    registryValidationExposesSharedBoundaryRules();
    System.out.println("PASS RegistryModelsTest");
  }

  private static void gadgetSummaryCarriesMaskedIdAndOriginDefaults() {
    GadgetSummary summary =
        new GadgetSummary(
            "laptop-agent",
            Provider.NIXOS,
            true,
            Optional.of("pr_gad_...8f3a"),
            Optional.of(100L),
            "adb");
    GadgetSummary legacy = new GadgetSummary("legacy-agent", Provider.TERMUX, false);

    assertEquals("laptop-agent", summary.name());
    assertEquals(Optional.of("pr_gad_...8f3a"), summary.tokenId());
    assertEquals(Optional.of(100L), summary.createdAt());
    assertEquals("adb", summary.createdBy());
    assertEquals(Optional.empty(), legacy.tokenId());
    assertEquals(Optional.empty(), legacy.createdAt());
    assertEquals("", legacy.createdBy());
    assertThrows(
        IllegalArgumentException.class, () -> new GadgetSummary(" ", Provider.NIXOS, true));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GadgetSummary("bad", Provider.NIXOS, true, Optional.of(" "), Optional.empty(), ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GadgetSummary(
                "bad", Provider.NIXOS, true, Optional.of("pr_gad_...8f3a"), Optional.of(-1L), ""));
  }

  private static void shortcutModesGateTunnelAndLocalExposure() {
    assertEquals(true, ShortcutMode.AUTO.allowsTunnel());
    assertEquals(true, ShortcutMode.AUTO.allowsLocalExposure());
    assertEquals(false, ShortcutMode.LOCAL_ONLY.allowsTunnel());
    assertEquals(true, ShortcutMode.LOCAL_ONLY.allowsLocalExposure());
    assertEquals(true, ShortcutMode.NEVER.allowsTunnel());
    assertEquals(false, ShortcutMode.NEVER.allowsLocalExposure());
  }

  private static void routeRoundTripsJson() {
    Route route = herdrRoute();

    assertEquals(ROUTE_JSON, route.toJson());
    assertEquals(route, Route.fromJson(ROUTE_JSON));
  }

  private static void routeRejectsPublicPathWithoutSlash() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new Route(
                    "herdr",
                    Provider.NIXOS,
                    Protocol.WEBSITE,
                    "herdr",
                    "http://127.0.0.1:7681",
                    AuthMode.GATEWAY_LOGIN,
                    RouteStatus.ACTIVE,
                    TunnelProvider.CLOUDFLARE_QUICK,
                    ResolutionMode.REDIRECT,
                    TunnelOwner.SUPERVISED,
                    UpdateMode.PUSH_PULL,
                    HandoverMode.ACK_BARRIER,
                    ShortcutMode.AUTO,
                    ""));

    assertContains("publicPath", error.getMessage());
  }

  private static void routeRejectsInvalidPublicPathSegments() {
    for (String publicPath : List.of("/", "/herdr/docs", "/_admin", "/herdr/", "/herdr?x=1")) {
      IllegalArgumentException error =
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  new Route(
                      "herdr",
                      Provider.NIXOS,
                      Protocol.WEBSITE,
                      publicPath,
                      "http://127.0.0.1:7681",
                      AuthMode.GATEWAY_LOGIN,
                      RouteStatus.ACTIVE,
                      TunnelProvider.CLOUDFLARE_QUICK,
                      ResolutionMode.REDIRECT,
                      TunnelOwner.SUPERVISED,
                      UpdateMode.PUSH_PULL,
                      HandoverMode.ACK_BARRIER,
                      ShortcutMode.AUTO,
                      ""));
      assertContains("publicPath", error.getMessage());
    }
  }

  private static void candidateRoundTripsJson() {
    Candidate candidate =
        new Candidate(CandidateKind.HOTSPOT, "192.168.1.20:7681", 30, 1766000030000L);
    String json =
        "{\"kind\":\"hotspot\",\"address\":\"192.168.1.20:7681\",\"ttl\":30,"
            + "\"expiresAt\":1766000030000}";

    assertEquals(json, candidate.toJson());
    assertEquals(candidate, Candidate.fromJson(json));
  }

  private static void candidateRejectsUnsafeAddresses() {
    for (String address :
        List.of(
            "https://tunnel.example\r\nX-Injected: 1",
            "javascript:alert(1)",
            "data:text/html,boom",
            "127.0.0.1",
            "127.0.0.1:99999",
            "https://tunnel.example/path",
            "https://tunnel.example bad")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new Candidate(CandidateKind.TUNNEL, address, 60, 4_000_000_000_000L));
    }
  }

  private static void endpointRoundTripsJson() {
    Endpoint endpoint = herdrEndpoint();

    assertEquals(ENDPOINT_JSON, endpoint.toJson());
    assertEquals(endpoint, Endpoint.fromJson(ENDPOINT_JSON));
  }

  private static void endpointOmitsAbsentFallback() {
    Endpoint endpoint =
        new Endpoint(
            "herdr",
            "nixos-laptop",
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelOwner.SERVICE,
            "https://x.trycloudflare.com",
            1,
            1766000000000L,
            1766003600000L,
            EndpointHealth.HEALTHY,
            1766001800000L,
            Optional.empty(),
            List.of());

    String json = endpoint.toJson();

    assertEquals(false, json.contains("fallback"));
    assertEquals(endpoint, Endpoint.fromJson(json));
  }

  private static void endpointExpiryHonorsLeaseAndLifetimeDeadlines() {
    Endpoint endpoint = herdrEndpoint();

    assertEquals(false, endpoint.isExpiredAt(1766001800000L - 1L));
    assertEquals(true, endpoint.isExpiredAt(1766001800000L));
    assertEquals(true, endpoint.isExpiredAt(1766003600000L));
    Endpoint lifetimeEnded =
        new Endpoint(
            "herdr",
            "nixos-laptop",
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelOwner.SERVICE,
            "https://x.trycloudflare.com",
            3,
            1766000000000L,
            1766003600000L,
            EndpointHealth.HEALTHY,
            1766009000000L,
            Optional.empty(),
            List.of());
    assertEquals(false, lifetimeEnded.isExpiredAt(1766003600000L - 1L));
    assertEquals(true, lifetimeEnded.isExpiredAt(1766003600000L));
  }

  private static void endpointRejectsUnsafeAddresses() {
    long issuedAt = 4_000_000_000_000L;
    for (String address :
        List.of(
            "https://one.example\r\nLocation: javascript:alert(1)",
            "https://one.example\nX: y",
            "javascript:alert(1)",
            "data:text/html,boom",
            "ftp://one.example",
            "https://one.example/path",
            "one.example",
            "one.example:0",
            "one.example:70000",
            "https://one.example:bad")) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              new Endpoint(
                  "herdr",
                  "nixos-laptop",
                  TunnelProvider.CLOUDFLARE_QUICK,
                  TunnelOwner.SERVICE,
                  address,
                  1,
                  issuedAt,
                  issuedAt + 300_000L,
                  EndpointHealth.HEALTHY,
                  issuedAt + 100_000L,
                  Optional.empty(),
                  List.of()));
    }
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Endpoint(
                "herdr",
                "nixos-laptop",
                TunnelProvider.CLOUDFLARE_QUICK,
                TunnelOwner.SERVICE,
                "https://one.example",
                1,
                issuedAt,
                issuedAt + 300_000L,
                EndpointHealth.HEALTHY,
                issuedAt + 100_000L,
                Optional.of("javascript:alert(1)"),
                List.of()));
  }

  private static void gadgetRoundTripsJson() {
    Gadget gadget = new Gadget("nixos-laptop", Provider.NIXOS, Optional.empty());
    String json = "{\"name\":\"nixos-laptop\",\"provider\":\"nixos\"}";

    assertEquals(json, gadget.toJson());
    assertEquals(gadget, Gadget.fromJson(json));
  }

  private static void gadgetOmitsAbsentTokenHash() {
    Gadget gadget = new Gadget("termux-phone", Provider.TERMUX, Optional.empty());
    String json = "{\"name\":\"termux-phone\",\"provider\":\"termux\"}";

    assertEquals(json, gadget.toJson());
    assertEquals(gadget, Gadget.fromJson(json));
  }

  private static void gadgetJsonOmitsTokenHash() {
    Gadget gadget = new Gadget("nixos-laptop", Provider.NIXOS, Optional.of("abc123"));

    String json = gadget.toJson();

    assertEquals("{\"name\":\"nixos-laptop\",\"provider\":\"nixos\"}", json);
  }

  private static void enumsUseSchemaWireValues() {
    assertEquals("phone-apps", Provider.PHONE_APPS.wireValue());
    assertEquals("termux", Provider.TERMUX.wireValue());
    assertEquals("nixos", Provider.NIXOS.wireValue());
    assertEquals("Muse", Provider.MUSE.wireValue());
    assertEquals(Provider.MUSE, Provider.fromWire("Muse"));

    assertEquals("website", Protocol.WEBSITE.wireValue());
    assertEquals("http-api", Protocol.HTTP_API.wireValue());
    assertEquals("websocket", Protocol.WEBSOCKET.wireValue());
    assertEquals("ssh", Protocol.SSH.wireValue());
    assertEquals("tcp", Protocol.TCP.wireValue());

    assertEquals("gateway-login", AuthMode.GATEWAY_LOGIN.wireValue());
    assertEquals("per-service-token", AuthMode.PER_SERVICE_TOKEN.wireValue());
    assertEquals("service-own-auth", AuthMode.SERVICE_OWN_AUTH.wireValue());
    assertEquals("public", AuthMode.PUBLIC.wireValue());

    assertEquals("draft", RouteStatus.DRAFT.wireValue());
    assertEquals("active", RouteStatus.ACTIVE.wireValue());
    assertEquals("paused", RouteStatus.PAUSED.wireValue());

    assertEquals("auto", TunnelProvider.AUTO.wireValue());
    assertEquals("cloudflare-quick", TunnelProvider.CLOUDFLARE_QUICK.wireValue());
    assertEquals("pinggy", TunnelProvider.PINGGY.wireValue());
    assertEquals("localhost-run", TunnelProvider.LOCALHOST_RUN.wireValue());
    assertEquals("serveo", TunnelProvider.SERVEO.wireValue());
    assertEquals("bore", TunnelProvider.BORE.wireValue());
    assertEquals("zrok", TunnelProvider.ZROK.wireValue());
    assertEquals("tailscale-funnel", TunnelProvider.TAILSCALE_FUNNEL.wireValue());
    assertEquals("tailscale-serve", TunnelProvider.TAILSCALE_SERVE.wireValue());
    assertEquals("ngrok-direct", TunnelProvider.NGROK_DIRECT.wireValue());

    assertEquals("redirect", ResolutionMode.REDIRECT.wireValue());
    assertEquals("directory", ResolutionMode.DIRECTORY.wireValue());
    assertEquals("dns-cname", ResolutionMode.DNS_CNAME.wireValue());
    assertEquals("dns-txt", ResolutionMode.DNS_TXT.wireValue());
    assertEquals("proxy-fallback", ResolutionMode.PROXY_FALLBACK.wireValue());

    assertEquals("supervised", TunnelOwner.SUPERVISED.wireValue());
    assertEquals("service", TunnelOwner.SERVICE.wireValue());
    assertEquals("phone", TunnelOwner.PHONE.wireValue());

    assertEquals("push-pull", UpdateMode.PUSH_PULL.wireValue());
    assertEquals("pull-only", UpdateMode.PULL_ONLY.wireValue());
    assertEquals("push-webhook", UpdateMode.PUSH_WEBHOOK.wireValue());

    assertEquals("ack-barrier", HandoverMode.ACK_BARRIER.wireValue());
    assertEquals("overlap-timer", HandoverMode.OVERLAP_TIMER.wireValue());
    assertEquals("immediate", HandoverMode.IMMEDIATE.wireValue());

    assertEquals("auto", ShortcutMode.AUTO.wireValue());
    assertEquals("never", ShortcutMode.NEVER.wireValue());
    assertEquals("local-only", ShortcutMode.LOCAL_ONLY.wireValue());

    assertEquals("loopback", CandidateKind.LOOPBACK.wireValue());
    assertEquals("lan", CandidateKind.LAN.wireValue());
    assertEquals("hotspot", CandidateKind.HOTSPOT.wireValue());
    assertEquals("usb", CandidateKind.USB.wireValue());
    assertEquals("overlay", CandidateKind.OVERLAY.wireValue());
    assertEquals("tunnel", CandidateKind.TUNNEL.wireValue());
    assertEquals("proxy-fallback", CandidateKind.PROXY_FALLBACK.wireValue());

    assertEquals("healthy", EndpointHealth.HEALTHY.wireValue());
    assertEquals("unhealthy", EndpointHealth.UNHEALTHY.wireValue());
    assertEquals("unknown", EndpointHealth.UNKNOWN.wireValue());
  }

  private static void jsonRejectsUnknownEnumValue() {
    String badJson = ROUTE_JSON.replace("\"website\"", "\"gopher\"");

    IllegalArgumentException error =
        assertThrows(IllegalArgumentException.class, () -> Route.fromJson(badJson));

    assertContains("gopher", error.getMessage());
  }

  private static void registryValidationExposesSharedBoundaryRules() {
    assertEquals("herdr", RegistryValidation.requireText("herdr", "name"));
    assertEquals("/herdr", RegistryValidation.requirePublicPath("/herdr"));
    assertContains(
        "name",
        assertThrows(
                IllegalArgumentException.class, () -> RegistryValidation.requireText(" ", "name"))
            .getMessage());
    assertContains(
        "publicPath",
        assertThrows(
                IllegalArgumentException.class,
                () -> RegistryValidation.requirePublicPath("/_admin"))
            .getMessage());
    assertEquals("127.0.0.1:7681", RegistryValidation.requireAddress("127.0.0.1:7681", "upstream"));
  }

  private static Route herdrRoute() {
    return new Route(
        "herdr",
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/herdr",
        "http://127.0.0.1:7681",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.CLOUDFLARE_QUICK,
        ResolutionMode.REDIRECT,
        TunnelOwner.SUPERVISED,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "via ttyd");
  }

  private static Endpoint herdrEndpoint() {
    Candidate candidate =
        new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 30, 1766000030000L);
    return new Endpoint(
        "herdr",
        "nixos-laptop",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SERVICE,
        "https://x.trycloudflare.com",
        3,
        1766000000000L,
        1766003600000L,
        EndpointHealth.HEALTHY,
        1766001800000L,
        Optional.of("https://old.trycloudflare.com"),
        List.of(candidate));
  }

  private static IllegalArgumentException assertThrows(
      Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return (IllegalArgumentException) error;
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
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
