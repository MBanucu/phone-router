package dev.mbanucu.phonerouter.core.auth;

/** Directory auth surface whose strategy selects an ordered auth provider chain. */
public enum AuthSurface {
  ADMIN("admin"),
  DIRECTORY("directory"),
  AGENT("agent"),
  EVENTS("events"),
  RESOLVE("resolve");

  private final String wireValue;

  AuthSurface(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static AuthSurface fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("auth surface must not be null");
    }
    for (AuthSurface surface : values()) {
      if (surface.wireValue.equals(wireValue)) {
        return surface;
      }
    }
    throw new IllegalArgumentException("unknown auth surface: " + wireValue);
  }
}
