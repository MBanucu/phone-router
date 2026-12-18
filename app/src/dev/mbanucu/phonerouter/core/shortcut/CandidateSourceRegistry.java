package dev.mbanucu.phonerouter.core.shortcut;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Registry of candidate sources, looked up by source kind. */
public final class CandidateSourceRegistry {
  private static final Comparator<CandidateSource> BY_KIND =
      Comparator.comparing(source -> source.kind().wireValue());

  private final Map<CandidateSourceKind, CandidateSource> sources =
      new EnumMap<>(CandidateSourceKind.class);

  public void register(CandidateSource source) {
    if (source == null) {
      throw new IllegalArgumentException("source must not be null");
    }
    CandidateSourceKind kind = source.kind();
    if (kind == null) {
      throw new IllegalArgumentException("source kind must not be null");
    }
    if (source.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + kind.wireValue());
    }
    if (sources.containsKey(kind)) {
      throw new IllegalArgumentException(
          "candidate source already registered: " + kind.wireValue());
    }
    sources.put(kind, source);
  }

  public Optional<CandidateSource> find(CandidateSourceKind kind) {
    if (kind == null) {
      throw new IllegalArgumentException("source kind must not be null");
    }
    return Optional.ofNullable(sources.get(kind));
  }

  public CandidateSource require(CandidateSourceKind kind) {
    return find(kind)
        .orElseThrow(
            () -> new IllegalArgumentException("unknown candidate source: " + kind.wireValue()));
  }

  public List<CandidateSource> sources() {
    List<CandidateSource> sorted = new ArrayList<>(sources.values());
    sorted.sort(BY_KIND);
    return List.copyOf(sorted);
  }

  public String capabilityTable() {
    return CandidateSourceCapabilityTable.render(sources.values());
  }
}
