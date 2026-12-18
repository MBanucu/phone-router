package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Publishes USB tethering addresses from RNDIS/USB interfaces. */
public final class UsbCandidateSource implements CandidateSource {
  private final NetworkAddresses addresses;
  private final long ttlSeconds;
  private final CandidateSourceCapabilities capabilities =
      new CandidateSourceCapabilities(
          EnumSet.of(CandidateKind.USB), "USB tethering interface addresses");

  public UsbCandidateSource(NetworkAddresses addresses) {
    this(addresses, DEFAULT_TTL_SECONDS);
  }

  public UsbCandidateSource(NetworkAddresses addresses, long ttlSeconds) {
    if (addresses == null) {
      throw new IllegalArgumentException("addresses must not be null");
    }
    this.addresses = addresses;
    this.ttlSeconds = ShortcutValidation.requirePositive(ttlSeconds, "ttlSeconds");
  }

  @Override
  public CandidateSourceKind kind() {
    return CandidateSourceKind.USB;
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
      if (networkAddress.loopback()
          || networkAddress.linkLocal()
          || !isUsbInterface(networkAddress.interfaceName())) {
        continue;
      }
      offers.add(
          new SourceCandidate(
              CandidateKind.USB,
              ShortcutValidation.hostPort(networkAddress.address(), request.port()),
              ttlSeconds));
    }
    return List.copyOf(offers);
  }

  private static boolean isUsbInterface(String interfaceName) {
    String name = interfaceName.toLowerCase(Locale.ROOT);
    return name.startsWith("rndis") || name.startsWith("usb");
  }
}
