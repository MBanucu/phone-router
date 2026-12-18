package dev.mbanucu.phonerouter.core.auth;

/** Capability-declared unavailable stub for Tailscale identity headers; rejects every attempt. */
public final class TailscaleIdentityAuthProvider extends UnavailableAuthProvider {
  public TailscaleIdentityAuthProvider() {
    super(false, "Tailscale identity headers are not supported");
  }

  @Override
  public AuthProviderKind kind() {
    return AuthProviderKind.TAILSCALE_IDENTITY;
  }
}
