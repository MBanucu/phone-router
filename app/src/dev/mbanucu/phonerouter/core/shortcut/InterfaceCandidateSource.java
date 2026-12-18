package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Publishes hotspot and LAN addresses from active Wi-Fi, hotspot and Ethernet interfaces. */
public final class InterfaceCandidateSource implements CandidateSource {
  private final NetworkAddresses addresses;
  private final long ttlSeconds;
  private final CandidateSourceCapabilities capabilities =
      new CandidateSourceCapabilities(
          EnumSet.of(CandidateKind.LAN, CandidateKind.HOTSPOT),
          "hotspot and Wi-Fi interface addresses");

  public InterfaceCandidateSource(NetworkAddresses addresses) {
    this(addresses, DEFAULT_TTL_SECONDS);
  }

  public InterfaceCandidateSource(NetworkAddresses addresses, long ttlSeconds) {
    if (addresses == null) {
      throw new IllegalArgumentException("addresses must not be null");
    }
    this.addresses = addresses;
    this.ttlSeconds = ShortcutValidation.requirePositive(ttlSeconds, "ttlSeconds");
  }

  @Override
  public CandidateSourceKind kind() {
    return CandidateSourceKind.INTERFACE;
  }

  @Override
  public CandidateSourceCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public List<SourceCandidate> collect(CandidateRequest request, long now) {
    ShortcutValidation.requireRequest(request);
    ShortcutValidation.requireNonNegative(now, "now");
    List<NetworkAddress> current = addresses.current();
    if (current == null) {
      throw new IllegalStateException("network addresses provider returned null");
    }
    Set<SourceCandidate> offers = new LinkedHashSet<>();
    for (NetworkAddress networkAddress : current) {
      if (networkAddress == null) {
        throw new IllegalArgumentException("network address must not be null");
      }
      if (networkAddress.loopback() || networkAddress.linkLocal()) {
        continue;
      }
      classify(networkAddress.interfaceName())
          .ifPresent(kind ->
              offers.add(
                  new SourceCandidate(
                      kind,
                      ShortcutValidation.hostPort(networkAddress.address(), request.port()),
                      ttlSeconds)));
    }
    return List.copyOf(offers);
  }

  private static Optional<CandidateKind> classify(String interfaceName) {
    String name = interfaceName.toLowerCase(Locale.ROOT);
    if (name.startsWith("swlan")
        || name.startsWith("ap")
        || name.startsWith("softap")
        || name.startsWith("hotspot")) {
      return Optional.of(CandidateKind.HOTSPOT);
    }
    if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en")) {
      return Optional.of(CandidateKind.LAN);
    }
    return Optional.empty();
  }
}
