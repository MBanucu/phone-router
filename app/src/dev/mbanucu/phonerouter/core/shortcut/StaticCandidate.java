package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;

/** One statically configured shortcut candidate for a service. */
public record StaticCandidate(String service, CandidateKind kind, String address, long ttl) {

  public StaticCandidate {
    service = ShortcutValidation.requireService(service);
    if (kind == null) {
      throw new IllegalArgumentException("kind must not be null");
    }
    address = ShortcutValidation.requireText(address, "address");
    ttl = ShortcutValidation.requirePositive(ttl, "ttl");
  }
}
