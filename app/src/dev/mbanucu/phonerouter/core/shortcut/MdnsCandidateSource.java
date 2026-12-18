package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Publishes LAN shortcuts from the phone hostnames advertised over mDNS. */
public final class MdnsCandidateSource implements CandidateSource {
  private final MdnsHostnames hostnames;
  private final long ttlSeconds;
  private final CandidateSourceCapabilities capabilities =
      new CandidateSourceCapabilities(
          EnumSet.of(CandidateKind.LAN), "mDNS-advertised phone hostnames");

  public MdnsCandidateSource(MdnsHostnames hostnames) {
    this(hostnames, DEFAULT_TTL_SECONDS);
  }

  public MdnsCandidateSource(MdnsHostnames hostnames, long ttlSeconds) {
    if (hostnames == null) {
      throw new IllegalArgumentException("hostnames must not be null");
    }
    this.hostnames = hostnames;
    this.ttlSeconds = ShortcutValidation.requirePositive(ttlSeconds, "ttlSeconds");
  }

  @Override
  public CandidateSourceKind kind() {
    return CandidateSourceKind.MDNS;
  }

  @Override
  public CandidateSourceCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public List<SourceCandidate> collect(CandidateRequest request, long now) {
    ShortcutValidation.requireRequest(request);
    ShortcutValidation.requireNonNegative(now, "now");
    List<String> current = hostnames.current();
    if (current == null) {
      throw new IllegalStateException("mDNS hostnames provider returned null");
    }
    Set<SourceCandidate> offers = new LinkedHashSet<>();
    for (String host : current) {
      offers.add(
          new SourceCandidate(
              CandidateKind.LAN, ShortcutValidation.hostPort(host, request.port()), ttlSeconds));
    }
    return List.copyOf(offers);
  }
}
