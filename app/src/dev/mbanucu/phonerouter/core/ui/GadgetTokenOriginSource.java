package dev.mbanucu.phonerouter.core.ui;

import java.util.Optional;

/** Looks up the persisted creation origin for a gadget token. */
@FunctionalInterface
public interface GadgetTokenOriginSource {
  GadgetTokenOriginSource NONE = gadgetName -> Optional.empty();

  Optional<GadgetTokenOrigin> latestCreation(String gadgetName);
}
