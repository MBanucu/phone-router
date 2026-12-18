package dev.mbanucu.phonerouter.core.auth;

/**
 * Capability descriptor of one auth provider: whether it is implemented and wired (available),
 * whether it requires browser interaction, and a short description.
 */
public record AuthProviderCapabilities(boolean available, boolean interactive, String description) {

  public AuthProviderCapabilities {
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description must not be blank");
    }
    description = description.strip();
  }
}
