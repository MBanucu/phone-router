package dev.mbanucu.phonerouter.core.auth;

/** Capability-declared unavailable stub for mTLS client certificates; rejects every attempt. */
public final class MtlsAuthProvider extends UnavailableAuthProvider {
  public MtlsAuthProvider() {
    super(false, "mTLS client certificates are not supported");
  }

  @Override
  public AuthProviderKind kind() {
    return AuthProviderKind.MTLS;
  }
}
