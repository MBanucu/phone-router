package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.agent.GadgetLookup;

/** Production registration of the built-in auth providers behind the AuthProvider SPI. */
public final class BuiltInAuthProviders {
  private BuiltInAuthProviders() {}

  public static AuthProviderRegistry registry(
      TokenVerifier directoryTokens, GadgetLookup gadgets, SessionStore sessions) {
    if (directoryTokens == null) {
      throw new IllegalArgumentException("directoryTokens must not be null");
    }
    if (gadgets == null) {
      throw new IllegalArgumentException("gadgets must not be null");
    }
    if (sessions == null) {
      throw new IllegalArgumentException("sessions must not be null");
    }
    AuthProviderRegistry registry = new AuthProviderRegistry();
    registry.register(new BearerAuthProvider(directoryTokens, gadgets));
    registry.register(new DirectoryLoginAuthProvider(sessions));
    registry.register(new MtlsAuthProvider());
    registry.register(new TailscaleIdentityAuthProvider());
    registry.register(new BasicAuthProvider());
    return registry;
  }
}
