package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Publishes overlay shortcuts from the phone's Tailscale addresses. */
public final class TailscaleCandidateSource implements CandidateSource {
  private final TailscaleAddresses addresses;
  private final long ttlSeconds;
  private final CandidateSourceCapabilities capabilities =
      new CandidateSourceCapabilities(
          EnumSet.of(CandidateKind.OVERLAY), "Tailscale overlay addresses");

  public TailscaleCandidateSource(TailscaleAddresses addresses) {
    this(addresses, DEFAULT_TTL_SECONDS);
  }

  public TailscaleCandidateSource(TailscaleAddresses addresses, long ttlSeconds) {
    if (addresses == null) {
      throw new IllegalArgumentException("addresses must not be null");
    }
    this.addresses = addresses;
    this.ttlSeconds = ShortcutValidation.requirePositive(ttlSeconds, "ttlSeconds");
  }

  @Override
  public CandidateSourceKind kind() {
    return CandidateSourceKind.TAILSCALE;
  }

  @Override
  public CandidateSourceCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public List<SourceCandidate> collect(CandidateRequest request, long now) {
    ShortcutValidation.requireRequest(request);
    ShortcutValidation.requireNonNegative(now, "now");
    List<String> current = addresses.current();
    if (current == null) {
      throw new IllegalStateException("Tailscale addresses provider returned null");
    }
    Set<SourceCandidate> offers = new LinkedHashSet<>();
    for (String address : current) {
      offers.add(
          new SourceCandidate(
              CandidateKind.OVERLAY,
              ShortcutValidation.hostPort(address, request.port()),
              ttlSeconds));
    }
    return List.copyOf(offers);
  }
}
