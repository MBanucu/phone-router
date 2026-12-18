package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.registry.Provider;

/** A gadget token's one-time plaintext together with the gadget it belongs to. */
public record IssuedGadgetToken(String gadgetName, Provider provider, String token) {
  public IssuedGadgetToken {
    if (gadgetName == null || gadgetName.isBlank()) {
      throw new IllegalArgumentException("gadgetName must not be blank");
    }
    if (provider == null) {
      throw new IllegalArgumentException("provider must not be null");
    }
    if (token == null || token.isBlank()) {
      throw new IllegalArgumentException("token must not be blank");
    }
  }

  @Override
  public String toString() {
    return "IssuedGadgetToken[gadgetName="
        + gadgetName
        + ", provider="
        + provider
        + ", token=REDACTED]";
  }
}
