package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Merges candidate offers: drops expired entries, dedupes kind+address, ranks by shortcut order.
 */
public final class CandidateMergeStrategy {

  public List<Candidate> merge(Collection<Candidate> candidates, long now) {
    if (candidates == null) {
      throw new IllegalArgumentException("candidates must not be null");
    }
    ShortcutValidation.requireNonNegative(now, "now");
    Map<String, Candidate> deduped = new LinkedHashMap<>();
    for (Candidate candidate : candidates) {
      if (candidate == null) {
        throw new IllegalArgumentException("candidate must not be null");
      }
      if (candidate.expiresAt() <= now) {
        continue;
      }
      String key = candidate.kind().wireValue() + "\u0000" + candidate.address();
      Candidate existing = deduped.get(key);
      if (existing == null || candidate.expiresAt() > existing.expiresAt()) {
        deduped.put(key, candidate);
      }
    }
    List<Candidate> ranked = new ArrayList<>(deduped.values());
    ranked.sort(
        Comparator.comparingInt((Candidate candidate) -> CandidateRanking.rank(candidate.kind()))
            .thenComparing(Candidate::address)
            .thenComparing(candidate -> candidate.kind().wireValue()));
    return List.copyOf(ranked);
  }
}
