package dev.mbanucu.phonerouter.core.auth;

/** Authentication method a provider implements, stored as a stable lowercase wire value. */
public enum AuthProviderKind {
  BASIC("basic"),
  BEARER("bearer"),
  DIRECTORY_LOGIN("directory-login"),
  MTLS("mtls"),
  TAILSCALE_IDENTITY("tailscale-identity");

  private final String wireValue;

  AuthProviderKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static AuthProviderKind fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("auth provider kind must not be null");
    }
    for (AuthProviderKind kind : values()) {
      if (kind.wireValue.equals(wireValue)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown auth provider kind: " + wireValue);
  }
}
