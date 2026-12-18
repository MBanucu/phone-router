package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/** Capability descriptor of one candidate source: which candidate kinds it publishes and why. */
public record CandidateSourceCapabilities(Set<CandidateKind> kinds, String description) {

  public CandidateSourceCapabilities {
    if (kinds == null || kinds.isEmpty()) {
      throw new IllegalArgumentException("kinds must not be empty");
    }
    EnumSet<CandidateKind> copy = EnumSet.noneOf(CandidateKind.class);
    for (CandidateKind kind : kinds) {
      if (kind == null) {
        throw new IllegalArgumentException("candidate kind must not be null");
      }
      copy.add(kind);
    }
    kinds = Collections.unmodifiableSet(copy);
    description = ShortcutValidation.requireText(description, "description");
  }
}
