package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.agent.GadgetLookup;
import java.util.Objects;
import java.util.Optional;

/**
 * Built-in bearer provider wrapping the existing token checks: the directory verifier for admin and
 * fallback resolve access, and the per-gadget lookup for agents, events and owning-gadget resolve.
 */
public final class BearerAuthProvider implements AuthProvider {
  private static final AuthProviderCapabilities CAPABILITIES =
      new AuthProviderCapabilities(
          true, false, "Authorization bearer token for directory admin, agents and events");

  private final TokenVerifier directoryTokens;
  private final GadgetLookup gadgets;

  public BearerAuthProvider(TokenVerifier directoryTokens, GadgetLookup gadgets) {
    if (directoryTokens == null) {
      throw new IllegalArgumentException("directoryTokens must not be null");
    }
    if (gadgets == null) {
      throw new IllegalArgumentException("gadgets must not be null");
    }
    this.directoryTokens = directoryTokens;
    this.gadgets = gadgets;
  }

  @Override
  public AuthProviderKind kind() {
    return AuthProviderKind.BEARER;
  }

  @Override
  public AuthProviderCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public Optional<AuthIdentity> authenticate(AuthRequest request) {
    Objects.requireNonNull(request, "request");
    if (!capabilities().available()) {
      return Optional.empty();
    }
    Optional<String> token = BearerToken.from(request.request());
    if (token.isEmpty()) {
      return Optional.empty();
    }
    return switch (request.surface()) {
      case ADMIN -> directoryIdentity(token.get());
      case AGENT, EVENTS -> gadgetIdentity(token.get());
      case RESOLVE -> {
        Optional<AuthIdentity> gadget = gadgetIdentity(token.get());
        yield gadget.isPresent() ? gadget : directoryIdentity(token.get());
      }
      case DIRECTORY -> Optional.empty();
    };
  }

  private Optional<AuthIdentity> directoryIdentity(String token) {
    return directoryTokens.verify(token) ? Optional.of(AuthIdentity.directory()) : Optional.empty();
  }

  private Optional<AuthIdentity> gadgetIdentity(String token) {
    return gadgets.gadgetFor(token).map(AuthIdentity::gadget);
  }
}
