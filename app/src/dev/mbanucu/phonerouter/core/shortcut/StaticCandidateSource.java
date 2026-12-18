package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Publishes shortcut candidates from static configuration, grouped by service. */
public final class StaticCandidateSource implements CandidateSource {
  private final Map<String, List<SourceCandidate>> offersByService;
  private final CandidateSourceCapabilities capabilities;

  public StaticCandidateSource(List<StaticCandidate> configured) {
    if (configured == null || configured.isEmpty()) {
      throw new IllegalArgumentException("configured candidates must not be empty");
    }
    EnumSet<CandidateKind> kinds = EnumSet.noneOf(CandidateKind.class);
    Map<String, List<SourceCandidate>> grouped = new LinkedHashMap<>();
    for (StaticCandidate entry : configured) {
      if (entry == null) {
        throw new IllegalArgumentException("configured candidate must not be null");
      }
      kinds.add(entry.kind());
      grouped
          .computeIfAbsent(entry.service(), ignored -> new ArrayList<>())
          .add(new SourceCandidate(entry.kind(), entry.address(), entry.ttl()));
    }
    Map<String, List<SourceCandidate>> immutable = new LinkedHashMap<>();
    grouped.forEach((service, offers) -> immutable.put(service, List.copyOf(offers)));
    this.offersByService = Map.copyOf(immutable);
    this.capabilities = new CandidateSourceCapabilities(kinds, "configured static candidates");
  }

  @Override
  public CandidateSourceKind kind() {
    return CandidateSourceKind.STATIC;
  }

  @Override
  public CandidateSourceCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public List<SourceCandidate> collect(CandidateRequest request, long now) {
    ShortcutValidation.requireRequest(request);
    ShortcutValidation.requireNonNegative(now, "now");
    return offersByService.getOrDefault(request.service(), List.of());
  }
}
