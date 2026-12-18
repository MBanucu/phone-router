package dev.mbanucu.phonerouter.core.auth;

/** Capability-declared unavailable stub for HTTP basic auth; rejects every attempt. */
public final class BasicAuthProvider extends UnavailableAuthProvider {
  public BasicAuthProvider() {
    super(true, "HTTP basic auth is not implemented");
  }

  @Override
  public AuthProviderKind kind() {
    return AuthProviderKind.BASIC;
  }
}
