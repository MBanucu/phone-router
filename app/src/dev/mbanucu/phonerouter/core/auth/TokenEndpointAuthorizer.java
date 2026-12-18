package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.agent.GadgetLookup;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import java.util.Objects;
import java.util.Optional;

/**
 * Authorizes the full local view to the directory token, the gadget that owns the endpoint, or a
 * browser with a valid session cookie. Other gadget tokens and anonymous callers stay filtered.
 */
public final class TokenEndpointAuthorizer implements EndpointAuthorizer {
  private final AuthProviderSelector selector;
  private final AuthStrategy strategy;

  public TokenEndpointAuthorizer(
      TokenVerifier directoryTokens, GadgetLookup gadgets, SessionStore sessions) {
    this(
        BuiltInAuthProviders.registry(directoryTokens, gadgets, sessions),
        AuthSelectionConfig.defaults());
  }

  public TokenEndpointAuthorizer(AuthProviderRegistry providers, AuthSelectionConfig selection) {
    Objects.requireNonNull(providers, "providers");
    Objects.requireNonNull(selection, "selection");
    this.selector = new AuthProviderSelector(providers);
    this.strategy = selection.strategyFor(AuthSurface.RESOLVE);
  }

  @Override
  public boolean maySeeLocal(Request request, Endpoint endpoint) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(endpoint, "endpoint");
    Optional<AuthIdentity> identity =
        selector.authenticate(strategy, new AuthRequest(AuthSurface.RESOLVE, request));
    if (identity.isEmpty()) {
      return false;
    }
    AuthIdentity authenticated = identity.get();
    if (authenticated.provider() == AuthProviderKind.BEARER) {
      return authenticated.isDirectory() || authenticated.subject().equals(endpoint.gadget());
    }
    return true;
  }
}
