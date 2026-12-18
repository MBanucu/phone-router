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
  private final TokenVerifier directoryTokens;
  private final GadgetLookup gadgets;
  private final SessionStore sessions;

  public TokenEndpointAuthorizer(
      TokenVerifier directoryTokens, GadgetLookup gadgets, SessionStore sessions) {
    this.directoryTokens = Objects.requireNonNull(directoryTokens, "directoryTokens");
    this.gadgets = Objects.requireNonNull(gadgets, "gadgets");
    this.sessions = Objects.requireNonNull(sessions, "sessions");
  }

  @Override
  public boolean maySeeLocal(Request request, Endpoint endpoint) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(endpoint, "endpoint");
    Optional<String> bearer = BearerToken.from(request);
    if (bearer.isPresent() && bearerAuthorizes(bearer.get(), endpoint)) {
      return true;
    }
    return SessionCookie.valueFrom(request).map(sessions::isValid).orElse(false);
  }

  private boolean bearerAuthorizes(String token, Endpoint endpoint) {
    Optional<String> gadget = gadgets.gadgetFor(token);
    if (gadget.isPresent()) {
      return gadget.get().equals(endpoint.gadget());
    }
    return directoryTokens.verify(token);
  }
}
