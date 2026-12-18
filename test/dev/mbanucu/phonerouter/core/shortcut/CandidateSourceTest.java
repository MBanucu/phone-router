package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** JVM tests for the candidate-source SPI, built-in sources, merge strategy and publisher. */
public final class CandidateSourceTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final CandidateRequest HERDR = new CandidateRequest("herdr", 7681);

  public static void main(String[] args) {
    registryResolvesSourcesAndRendersCapabilityTable();
    interfaceSourcePublishesHotspotAndLanAddressesWithPort();
    usbSourcePublishesUsbInterfacesOnly();
    agentSourceStoresLocalCandidatesAndWithdraws();
    staticSourceFiltersConfiguredServiceCandidates();
    tailscaleAndMdnsSourcesBuildOverlayAndLanAddresses();
    tailscaleCliReportsAddressesAndFailsEmpty();
    mergeStrategyFiltersDedupesAndRanksCandidates();
    publisherRefreshesWithdrawsAndExpiresTtl();
    capabilitiesAndRequestsValidateInput();
    System.out.println("PASS CandidateSourceTest");
  }

  private static void registryResolvesSourcesAndRendersCapabilityTable() {
    CandidateSourceRegistry registry = new CandidateSourceRegistry();
    FakeSource mdns =
        new FakeSource(
            CandidateSourceKind.MDNS,
            new CandidateSourceCapabilities(EnumSet.of(CandidateKind.LAN), "mdns | hints"),
            List.of());
    FakeSource iface =
        new FakeSource(
            CandidateSourceKind.INTERFACE,
            new CandidateSourceCapabilities(
                EnumSet.of(CandidateKind.LAN, CandidateKind.HOTSPOT), "interface addresses"),
            List.of());
    registry.register(mdns);
    registry.register(iface);

    assertEquals(Optional.of(mdns), registry.find(CandidateSourceKind.MDNS));
    assertEquals(iface, registry.require(CandidateSourceKind.INTERFACE));
    assertEquals(Optional.empty(), registry.find(CandidateSourceKind.STATIC));
    IllegalArgumentException missing =
        assertThrows(
            IllegalArgumentException.class, () -> registry.require(CandidateSourceKind.STATIC));
    assertContains("static", missing.getMessage());
    assertEquals(List.of(iface, mdns), registry.sources());
    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                registry.register(
                    new FakeSource(
                        CandidateSourceKind.MDNS,
                        new CandidateSourceCapabilities(
                            EnumSet.of(CandidateKind.LAN), "duplicate"),
                        List.of())));
    assertContains("already registered", duplicate.getMessage());

    String expected =
        String.join(
            "\n",
            "| Source | Kinds | Description |",
            "| --- | --- | --- |",
            "| interface | hotspot, lan | interface addresses |",
            "| mdns | lan | mdns \\| hints |");
    assertEquals(expected, registry.capabilityTable());

    assertThrows(IllegalArgumentException.class, () -> registry.register(null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            registry.register(
                new FakeSource(
                    null,
                    new CandidateSourceCapabilities(EnumSet.of(CandidateKind.LAN), "desc"),
                    List.of())));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            registry.register(
                new FakeSource(
                    CandidateSourceKind.STATIC,
                    null,
                    List.of())));
    assertThrows(IllegalArgumentException.class, () -> registry.find(null));
  }

  private static void interfaceSourcePublishesHotspotAndLanAddressesWithPort() {
    InterfaceCandidateSource source =
        new InterfaceCandidateSource(
            () ->
                List.of(
                    new NetworkAddress("swlan0", "192.168.43.10", false, false),
                    new NetworkAddress("wlan0", "192.168.1.20", false, false),
                    new NetworkAddress("ap0", "10.0.0.1", false, false),
                    new NetworkAddress("eth0", "10.0.0.2", false, false),
                    new NetworkAddress("wlan0", "2001:db8::1", false, false),
                    new NetworkAddress("lo", "127.0.0.1", true, false),
                    new NetworkAddress("wlan0", "fe80::1", false, true),
                    new NetworkAddress("rndis0", "192.168.42.1", false, false),
                    new NetworkAddress("usb0", "192.168.42.2", false, false),
                    new NetworkAddress("other0", "172.16.0.1", false, false)));

    assertEquals(CandidateSourceKind.INTERFACE, source.kind());
    assertEquals(
        EnumSet.of(CandidateKind.LAN, CandidateKind.HOTSPOT), source.capabilities().kinds());
    assertEquals(
        List.of(
            new SourceCandidate(CandidateKind.HOTSPOT, "192.168.43.10:7681", 30),
            new SourceCandidate(CandidateKind.LAN, "192.168.1.20:7681", 30),
            new SourceCandidate(CandidateKind.HOTSPOT, "10.0.0.1:7681", 30),
            new SourceCandidate(CandidateKind.LAN, "10.0.0.2:7681", 30),
            new SourceCandidate(CandidateKind.LAN, "[2001:db8::1]:7681", 30)),
        source.collect(HERDR, NOW));
    assertEquals(
        List.of(
            new SourceCandidate(CandidateKind.HOTSPOT, "10.0.0.1:22", 30),
            new SourceCandidate(CandidateKind.LAN, "10.0.0.2:22", 30)),
        source.collect(new CandidateRequest("ssh", 22), NOW).subList(2, 4));
  }

  private static void usbSourcePublishesUsbInterfacesOnly() {
    UsbCandidateSource source =
        new UsbCandidateSource(
            () ->
                List.of(
                    new NetworkAddress("rndis0", "192.168.42.129", false, false),
                    new NetworkAddress("usb0", "192.168.42.1", false, false),
                    new NetworkAddress("wlan0", "192.168.1.20", false, false),
                    new NetworkAddress("usb0", "fe80::2", false, true)));

    assertEquals(CandidateSourceKind.USB, source.kind());
    assertEquals(EnumSet.of(CandidateKind.USB), source.capabilities().kinds());
    assertEquals(
        List.of(
            new SourceCandidate(CandidateKind.USB, "192.168.42.129:7681", 30),
            new SourceCandidate(CandidateKind.USB, "192.168.42.1:7681", 30)),
        source.collect(HERDR, NOW));
    assertEquals(List.of(), new UsbCandidateSource(List::of).collect(HERDR, NOW));
  }

  private static void agentSourceStoresLocalCandidatesAndWithdraws() {
    AgentCandidateSource source = new AgentCandidateSource();
    List<Candidate> candidates =
        List.of(
            new Candidate(
                CandidateKind.LAN, "192.168.1.20:7681", 60, NOW + 60_000L),
            new Candidate(
                CandidateKind.OVERLAY, "100.64.0.7:7681", 20, NOW + 20_000L));
    source.register("herdr", candidates, NOW);

    assertEquals(CandidateSourceKind.AGENT, source.kind());
    assertEquals(
        Set.of(CandidateKind.LAN, CandidateKind.HOTSPOT, CandidateKind.USB, CandidateKind.OVERLAY),
        source.capabilities().kinds());
    assertEquals(
        List.of(
            new SourceCandidate(CandidateKind.LAN, "192.168.1.20:7681", 60),
            new SourceCandidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 20)),
        source.collect(HERDR, NOW));
    assertEquals(
        List.of(new SourceCandidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 1)),
        source.collect(HERDR, NOW + 19_500L));
    assertEquals(List.of(), source.collect(HERDR, NOW + 60_000L));
    assertEquals(List.of(), source.collect(new CandidateRequest("ssh", 22), NOW));

    source.withdraw("herdr");
    assertEquals(List.of(), source.collect(HERDR, NOW));

    IllegalArgumentException nonLocal =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                source.register(
                    "herdr",
                    List.of(
                        new Candidate(
                            CandidateKind.TUNNEL, "https://t.example", 60, NOW + 60_000L)),
                    NOW));
    assertContains("local", nonLocal.getMessage());
    assertThrows(IllegalArgumentException.class, () -> source.register(" ", candidates, NOW));
    assertThrows(IllegalArgumentException.class, () -> source.register("herdr", List.of(), NOW));
    assertThrows(
        IllegalArgumentException.class,
        () -> source.register("herdr", java.util.Arrays.asList((Candidate) null), NOW));
    assertThrows(IllegalArgumentException.class, () -> source.withdraw(null));
  }

  private static void staticSourceFiltersConfiguredServiceCandidates() {
    StaticCandidateSource source =
        new StaticCandidateSource(
            List.of(
                new StaticCandidate("herdr", CandidateKind.LAN, "192.168.1.20:7681", 45),
                new StaticCandidate("herdr", CandidateKind.USB, "192.168.42.5:7681", 20),
                new StaticCandidate("ssh", CandidateKind.OVERLAY, "100.64.0.7:22", 60)));

    assertEquals(CandidateSourceKind.STATIC, source.kind());
    assertEquals(
        EnumSet.of(CandidateKind.LAN, CandidateKind.USB, CandidateKind.OVERLAY),
        source.capabilities().kinds());
    assertEquals(
        List.of(
            new SourceCandidate(CandidateKind.LAN, "192.168.1.20:7681", 45),
            new SourceCandidate(CandidateKind.USB, "192.168.42.5:7681", 20)),
        source.collect(HERDR, NOW));
    assertEquals(
        List.of(new SourceCandidate(CandidateKind.OVERLAY, "100.64.0.7:22", 60)),
        source.collect(new CandidateRequest("ssh", 22), NOW));
    assertEquals(List.of(), source.collect(new CandidateRequest("missing", 80), NOW));

    assertThrows(
        IllegalArgumentException.class, () -> new StaticCandidateSource(null));
    assertThrows(
        IllegalArgumentException.class, () -> new StaticCandidateSource(List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new StaticCandidateSource(
                java.util.Arrays.asList((StaticCandidate) null)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new StaticCandidate(" ", CandidateKind.LAN, "192.168.1.20:7681", 30));
    assertThrows(
        IllegalArgumentException.class,
        () -> new StaticCandidate("herdr", null, "192.168.1.20:7681", 30));
    assertThrows(
        IllegalArgumentException.class,
        () -> new StaticCandidate("herdr", CandidateKind.LAN, " ", 30));
    assertThrows(
        IllegalArgumentException.class,
        () -> new StaticCandidate("herdr", CandidateKind.LAN, "192.168.1.20:7681", 0));
  }

  private static void tailscaleAndMdnsSourcesBuildOverlayAndLanAddresses() {
    TailscaleCandidateSource tailscale =
        new TailscaleCandidateSource(
            () -> List.of("100.64.0.7", "fd7a::7", "100.64.0.7"));
    assertEquals(CandidateSourceKind.TAILSCALE, tailscale.kind());
    assertEquals(EnumSet.of(CandidateKind.OVERLAY), tailscale.capabilities().kinds());
    assertEquals(
        List.of(
            new SourceCandidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 30),
            new SourceCandidate(CandidateKind.OVERLAY, "[fd7a::7]:7681", 30)),
        tailscale.collect(HERDR, NOW));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TailscaleCandidateSource(() -> List.of("not a host"))
                .collect(HERDR, NOW));
    assertThrows(
        IllegalArgumentException.class,
        () -> new TailscaleCandidateSource(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new TailscaleCandidateSource(List::of, 0));

    MdnsCandidateSource mdns = new MdnsCandidateSource(() -> List.of("phone.local"));
    assertEquals(CandidateSourceKind.MDNS, mdns.kind());
    assertEquals(EnumSet.of(CandidateKind.LAN), mdns.capabilities().kinds());
    assertEquals(
        List.of(new SourceCandidate(CandidateKind.LAN, "phone.local:7681", 30)),
        mdns.collect(HERDR, NOW));
    assertEquals(List.of(), new MdnsCandidateSource(List::of).collect(HERDR, NOW));
    assertThrows(
        IllegalArgumentException.class,
        () -> new MdnsCandidateSource(() -> List.of(" ")).collect(HERDR, NOW));
    assertThrows(IllegalArgumentException.class, () -> new MdnsCandidateSource(null));
  }

  private static void tailscaleCliReportsAddressesAndFailsEmpty() {
    TailscaleCliAddresses success =
        new TailscaleCliAddresses(
            List.of("sh", "-c", "printf '100.64.0.7\\n\\n100.64.0.8\\n'"),
            Duration.ofSeconds(2));
    assertEquals(List.of("100.64.0.7", "100.64.0.8"), success.current());

    TailscaleCliAddresses failure =
        new TailscaleCliAddresses(List.of("sh", "-c", "exit 3"), Duration.ofSeconds(2));
    assertEquals(List.of(), failure.current());

    TailscaleCliAddresses missing =
        new TailscaleCliAddresses(
            List.of("phone-router-no-such-tailscale-command"), Duration.ofSeconds(2));
    assertEquals(List.of(), missing.current());

    TailscaleCliAddresses timeout =
        new TailscaleCliAddresses(List.of("sleep", "5"), Duration.ofMillis(100));
    assertEquals(List.of(), timeout.current());

    assertThrows(
        IllegalArgumentException.class,
        () -> new TailscaleCliAddresses(List.of(), Duration.ofSeconds(1)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new TailscaleCliAddresses(List.of("tailscale"), Duration.ZERO));
  }

  private static void mergeStrategyFiltersDedupesAndRanksCandidates() {
    CandidateMergeStrategy strategy = new CandidateMergeStrategy();
    List<Candidate> candidates =
        List.of(
            new Candidate(CandidateKind.LAN, "192.168.1.20:7681", 30, NOW + 30_000L),
            new Candidate(CandidateKind.LAN, "192.168.1.20:7681", 90, NOW + 90_000L),
            new Candidate(CandidateKind.LAN, "10.0.0.2:7681", 30, NOW + 30_000L),
            new Candidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 60, NOW + 60_000L),
            new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 30, NOW + 30_000L),
            new Candidate(CandidateKind.USB, "192.168.42.1:7681", 30, NOW + 30_000L),
            new Candidate(CandidateKind.HOTSPOT, "192.168.43.1:7681", 30, NOW + 30_000L),
            new Candidate(CandidateKind.TUNNEL, "https://t.example", 60, NOW + 60_000L),
            new Candidate(CandidateKind.PROXY_FALLBACK, "http://proxy:8787", 60, NOW + 60_000L),
            new Candidate(CandidateKind.LAN, "192.168.1.99:7681", 30, NOW));

    List<Candidate> ranked = strategy.merge(candidates, NOW);

    assertEquals(
        List.of(
            CandidateKind.LOOPBACK,
            CandidateKind.HOTSPOT,
            CandidateKind.LAN,
            CandidateKind.LAN,
            CandidateKind.USB,
            CandidateKind.OVERLAY,
            CandidateKind.TUNNEL,
            CandidateKind.PROXY_FALLBACK),
        ranked.stream().map(Candidate::kind).toList());
    assertEquals("10.0.0.2:7681", ranked.get(2).address());
    assertEquals("192.168.1.20:7681", ranked.get(3).address());
    assertEquals(90L, ranked.get(3).ttl());
    assertEquals(NOW + 90_000L, ranked.get(3).expiresAt());
    assertEquals(List.of(), strategy.merge(List.of(), NOW));
    assertThrows(IllegalArgumentException.class, () -> strategy.merge(null, NOW));
    assertThrows(
        IllegalArgumentException.class,
        () -> strategy.merge(java.util.Arrays.asList((Candidate) null), NOW));
    assertThrows(IllegalArgumentException.class, () -> strategy.merge(List.of(), -1L));
  }

  private static void publisherRefreshesWithdrawsAndExpiresTtl() {
    CandidateSourceRegistry registry = new CandidateSourceRegistry();
    FakeSource staticSource =
        new FakeSource(
            CandidateSourceKind.STATIC,
            new CandidateSourceCapabilities(EnumSet.of(CandidateKind.LAN), "static"),
            new ArrayList<>(
                List.of(
                    new SourceCandidate(CandidateKind.LAN, "192.168.1.20:7681", 30),
                    new SourceCandidate(CandidateKind.LAN, "192.168.1.21:7681", 30))));
    FakeSource mdnsSource =
        new FakeSource(
            CandidateSourceKind.MDNS,
            new CandidateSourceCapabilities(EnumSet.of(CandidateKind.LAN), "mdns"),
            List.of(
                new SourceCandidate(CandidateKind.LAN, "192.168.1.20:7681", 60),
                new SourceCandidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 60)));
    registry.register(staticSource);
    registry.register(mdnsSource);
    CandidatePublisher publisher = new CandidatePublisher(registry);

    publisher.refreshAll(HERDR, NOW);
    List<Candidate> merged = publisher.candidates("herdr", NOW);
    assertEquals(
        List.of(
            new Candidate(CandidateKind.LAN, "192.168.1.20:7681", 60, NOW + 60_000L),
            new Candidate(CandidateKind.LAN, "192.168.1.21:7681", 30, NOW + 30_000L),
            new Candidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 60, NOW + 60_000L)),
        merged);
    assertEquals(
        List.of(
            new Candidate(CandidateKind.LAN, "192.168.1.20:7681", 60, NOW + 60_000L),
            new Candidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 60, NOW + 60_000L)),
        publisher.candidates("herdr", NOW + 30_000L));
    assertEquals(List.of(), publisher.candidates("herdr", NOW + 60_000L));

    publisher.withdraw(CandidateSourceKind.STATIC, "herdr");
    assertEquals(2, publisher.candidates("herdr", NOW).size());
    publisher.withdrawAll("herdr");
    assertEquals(List.of(), publisher.candidates("herdr", NOW));

    publisher.publish(
        CandidateSourceKind.STATIC,
        "herdr",
        List.of(new SourceCandidate(CandidateKind.LAN, "192.168.1.30:7681", 10)),
        NOW);
    assertEquals(
        List.of(new Candidate(CandidateKind.LAN, "192.168.1.30:7681", 10, NOW + 10_000L)),
        publisher.candidates("herdr", NOW));
    publisher.publish(CandidateSourceKind.STATIC, "herdr", List.of(), NOW);
    assertEquals(List.of(), publisher.candidates("herdr", NOW));

    staticSource.offers.clear();
    staticSource.offers.add(new SourceCandidate(CandidateKind.LAN, "192.168.1.31:7681", 30));
    publisher.refresh(CandidateSourceKind.STATIC, HERDR, NOW);
    assertEquals(
        List.of(new Candidate(CandidateKind.LAN, "192.168.1.31:7681", 30, NOW + 30_000L)),
        publisher.candidates("herdr", NOW));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            publisher.publish(
                CandidateSourceKind.TAILSCALE,
                "herdr",
                List.of(new SourceCandidate(CandidateKind.OVERLAY, "100.64.0.7:7681", 30)),
                NOW));
    assertThrows(IllegalArgumentException.class, () -> publisher.publish(null, "herdr", List.of(), NOW));
    assertThrows(
        IllegalArgumentException.class,
        () -> publisher.publish(CandidateSourceKind.STATIC, " ", List.of(), NOW));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            publisher.publish(
                CandidateSourceKind.STATIC,
                "herdr",
                java.util.Arrays.asList((SourceCandidate) null),
                NOW));
    assertThrows(IllegalArgumentException.class, () -> publisher.withdraw(null, "herdr"));
    assertThrows(IllegalArgumentException.class, () -> publisher.withdraw(CandidateSourceKind.STATIC, " "));
    assertThrows(IllegalArgumentException.class, () -> publisher.withdrawAll(" "));
    assertThrows(IllegalArgumentException.class, () -> publisher.candidates(" ", NOW));
    assertThrows(IllegalArgumentException.class, () -> publisher.candidates("herdr", -1L));
    assertThrows(IllegalArgumentException.class, () -> new CandidatePublisher(null));
  }

  private static void capabilitiesAndRequestsValidateInput() {
    CandidateSourceCapabilities capabilities =
        new CandidateSourceCapabilities(EnumSet.of(CandidateKind.LAN), " lan hints ");
    assertEquals(Set.of(CandidateKind.LAN), capabilities.kinds());
    assertEquals("lan hints", capabilities.description());
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidateSourceCapabilities(EnumSet.noneOf(CandidateKind.class), "desc"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidateSourceCapabilities(null, "desc"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CandidateSourceCapabilities(
                java.util.Arrays.asList((CandidateKind) null), "desc"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidateSourceCapabilities(EnumSet.of(CandidateKind.LAN), " "));

    assertEquals(CandidateSourceKind.INTERFACE, CandidateSourceKind.fromWire("interface"));
    assertEquals("mdns", CandidateSourceKind.MDNS.wireValue());
    assertThrows(IllegalArgumentException.class, () -> CandidateSourceKind.fromWire(null));
    assertThrows(IllegalArgumentException.class, () -> CandidateSourceKind.fromWire("bogus"));

    SourceCandidate offer = new SourceCandidate(CandidateKind.LAN, "192.168.1.20:7681", 30);
    assertEquals(
        new Candidate(CandidateKind.LAN, "192.168.1.20:7681", 30, NOW + 30_000L),
        offer.toCandidate(NOW));
    assertThrows(
        IllegalArgumentException.class,
        () -> new SourceCandidate(null, "192.168.1.20:7681", 30));
    assertThrows(
        IllegalArgumentException.class,
        () -> new SourceCandidate(CandidateKind.LAN, " ", 30));
    assertThrows(
        IllegalArgumentException.class,
        () -> new SourceCandidate(CandidateKind.LAN, "192.168.1.20:7681", 0));
    assertThrows(IllegalArgumentException.class, () -> offer.toCandidate(-1L));

    CandidateRequest request = new CandidateRequest("herdr", 7681);
    assertEquals("herdr", request.service());
    assertEquals(7681, request.port());
    assertThrows(IllegalArgumentException.class, () -> new CandidateRequest(" ", 7681));
    assertThrows(IllegalArgumentException.class, () -> new CandidateRequest("a/b", 7681));
    assertThrows(IllegalArgumentException.class, () -> new CandidateRequest("herdr", 0));
    assertThrows(IllegalArgumentException.class, () -> new CandidateRequest("herdr", 65536));

    NetworkAddress address = new NetworkAddress("wlan0", "192.168.1.20", false, false);
    assertEquals("wlan0", address.interfaceName());
    assertThrows(IllegalArgumentException.class, () -> new NetworkAddress(" ", "192.168.1.20", false, false));
    assertThrows(IllegalArgumentException.class, () -> new NetworkAddress("wlan0", " ", false, false));

    assertEquals(CandidateSourceKind.values().length, 6);
  }

  private static final class FakeSource implements CandidateSource {
    private final CandidateSourceKind kind;
    private final CandidateSourceCapabilities capabilities;
    private final List<SourceCandidate> offers;

    FakeSource(
        CandidateSourceKind kind,
        CandidateSourceCapabilities capabilities,
        List<SourceCandidate> offers) {
      this.kind = kind;
      this.capabilities = capabilities;
      this.offers = offers;
    }

    @Override
    public CandidateSourceKind kind() {
      return kind;
    }

    @Override
    public CandidateSourceCapabilities capabilities() {
      return capabilities;
    }

    @Override
    public List<SourceCandidate> collect(CandidateRequest request, long now) {
      return List.copyOf(offers);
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

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
