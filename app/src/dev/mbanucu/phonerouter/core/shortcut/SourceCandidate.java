package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;

/** One candidate offered by a source with a time-to-live in seconds. */
public record SourceCandidate(CandidateKind kind, String address, long ttl) {

  public SourceCandidate {
    if (kind == null) {
      throw new IllegalArgumentException("kind must not be null");
    }
    address = ShortcutValidation.requireText(address, "address");
    ttl = ShortcutValidation.requirePositive(ttl, "ttl");
  }

  public Candidate toCandidate(long now) {
    ShortcutValidation.requireNonNegative(now, "now");
    return new Candidate(kind, address, ttl, now + ttl * 1000L);
  }
}
