package dev.mbanucu.phonerouter.core.registry;

/** Safe gadget listing entry that never exposes the stored token hash. */
public record GadgetSummary(String name, Provider provider, boolean tokenActive) {
  public GadgetSummary {
    RegistryValidation.requireText(name, "name");
    RegistryValidation.requirePresent(provider, "provider");
  }
}
