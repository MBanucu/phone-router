package dev.mbanucu.phonerouter.core.auth;

import java.util.Objects;
import java.util.Optional;

/** Built-in directory-login provider wrapping existing browser session cookies. */
public final class DirectoryLoginAuthProvider implements AuthProvider {
  private static final AuthProviderCapabilities CAPABILITIES =
      new AuthProviderCapabilities(true, true, "browser login page issuing session cookies");

  private final SessionStore sessions;

  public DirectoryLoginAuthProvider(SessionStore sessions) {
    if (sessions == null) {
      throw new IllegalArgumentException("sessions must not be null");
    }
    this.sessions = sessions;
  }

  @Override
  public AuthProviderKind kind() {
    return AuthProviderKind.DIRECTORY_LOGIN;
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
    return SessionCookie.valueFrom(request.request())
        .filter(sessions::isValid)
        .map(token -> AuthIdentity.session());
  }
}
